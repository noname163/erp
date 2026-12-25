package com.dat.erp.storemanager;

import java.util.List;
import java.util.UUID;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import com.dat.erp.entities.Account;
import com.dat.erp.repositories.customrepositories.CompanyRepository;
import com.dat.erp.services.SecurityContextService;
import com.dat.erp.repositories.customrepositories.AccountRepository;

@RestController
@RequestMapping("/api/store-manager/trips")
@ConditionalOnProperty(name="app.store-manager.enabled", havingValue="true")
class StoreManagerAdminController {
    private static final String CSRF = StoreManagerAdminController.class.getName() + ".csrf";
    private final SecurityContextService security;
    private final CompanyRepository companies;
    private final AccountRepository accounts;
    private final StoreManagerGrantLedger ledger;
    private final JdbcTemplate db;
    private final String tenant, installation, origin, lookupToken;
    private final int port;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

    StoreManagerAdminController(SecurityContextService security, CompanyRepository companies, AccountRepository accounts,
            StoreManagerGrantLedger ledger, JdbcTemplate db,
            @Value("${app.store-manager.company}") String tenant,
            @Value("${app.store-manager.installation}") String installation,
            @Value("${app.store-manager.admin-origin}") String origin,
            @Value("${app.store-manager.lookup-token}") String lookupToken,
            @Value("${app.store-manager.lookup-port}") int port) {
        this.security=security; this.companies=companies; this.accounts=accounts; this.ledger=ledger; this.db=db;
        if (!tenant.matches("[A-Za-z0-9_-]{1,100}") || !installation.matches("[A-Za-z0-9_-]{1,100}")
                || !origin.matches("https://[A-Za-z0-9.-]+(:[0-9]+)?") || lookupToken.length()<32
                || port<1 || port>65535) throw new IllegalArgumentException("Invalid Manager configuration");
        this.tenant=tenant; this.installation=installation; this.origin=origin;
        this.lookupToken=lookupToken; this.port=port;
    }

    record Grant(long tripId, long version, boolean active, long accountId, long profileId) {}
    record Page(List<Grant> grants, String csrfToken) {}
    record Change(Long version, Long accountId, Long profileId, Boolean active, String reason) {}

    private Account administrator() {
        var user=security.getCurrentUser();
        if (!companies.findByCode(tenant).filter(c -> Boolean.FALSE.equals(c.getIsDeleted())).isPresent()) throw denied();
        if (user==null || user.getAccount()==null || user.getAccount().getId()==null) throw denied();
        var admin=accounts.findDriverCandidateById(user.getAccount().getId()).orElseThrow(StoreManagerAdminController::denied);
        if (!StoreManagerEligibility.grantAdministrator(admin,tenant)) throw denied();
        return admin;
    }

    private static ResponseStatusException denied() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN);
    }

    @GetMapping
    @Transactional(readOnly=true)
    Page list(@RequestParam(defaultValue="0") long after, HttpServletRequest req,
              jakarta.servlet.http.HttpServletResponse res) {
        administrator();
        res.setHeader("Cache-Control","no-store");
        var session=req.getSession();
        String token=(String)session.getAttribute(CSRF);
        if (token==null) {
            token=UUID.randomUUID().toString();
            session.setAttribute(CSRF,token);
        }
        return new Page(db.query("""
            SELECT trip_id, version, active, account_id, profile_id FROM store_manager_current_grant
            WHERE company_code=? AND installation=? AND trip_id>? ORDER BY trip_id LIMIT 100
            """,(rs,i)->new Grant(rs.getLong(1),rs.getLong(2),rs.getBoolean(3),rs.getLong(4),rs.getLong(5)),
            tenant,installation,after),token);
    }

    record CandidateQuery(String email) {}
    record Candidate(long accountId,long profileId,String name) {}

    @PostMapping(path="/candidate",consumes="application/json")
    @Transactional(readOnly=true)
    Candidate candidate(@RequestBody CandidateQuery query,HttpServletRequest req,
                        jakarta.servlet.http.HttpServletResponse res) {
        administrator();
        requireOriginAndToken(req);
        res.setHeader("Cache-Control","no-store");
        if(query.email()==null || query.email().length()>254 || !query.email().contains("@"))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        var matches=accounts.findDriverCandidatesByEmail(query.email().strip().toLowerCase(java.util.Locale.ROOT))
                .stream().filter(a->StoreManagerEligibility.managerIdentity(a,tenant)).toList();
        if(matches.size()!=1) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        var account=matches.get(0);
        var profile=account.getUserProfile();
        String name=java.util.stream.Stream.of(profile.getLastName(),profile.getFirstName())
                .filter(java.util.Objects::nonNull).collect(java.util.stream.Collectors.joining(" ")).strip();
        return new Candidate(account.getId(),profile.getId(),name);
    }

    @PutMapping(path="/{trip}",consumes="application/json")
    @Transactional
    Grant change(@PathVariable long trip,@RequestBody Change body,HttpServletRequest req) {
        var admin=administrator();
        requireOriginAndToken(req);
        if (trip<=0 || body.version()==null || body.version()<0 || body.version()==Long.MAX_VALUE
                || body.active()==null || body.accountId()==null || body.accountId()<=0
                || body.profileId()==null || body.profileId()<=0 || body.reason()==null
                || body.reason().isBlank() || body.reason().length()>500)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        if (body.active()) {
            var target=accounts.findDriverCandidateById(body.accountId()).orElseThrow(StoreManagerAdminController::denied);
            if (!StoreManagerEligibility.managerIdentity(target,tenant)
                    || !body.profileId().equals(target.getUserProfile().getId())) throw denied();
            verifyTrip(trip);
        }
        if (!ledger.change(new StoreManagerGrantLedger.Trip(tenant,installation,trip),body.version(),
                new StoreManagerGrantLedger.Identity(body.accountId(),body.profileId()),body.active(),
                admin.getId(),body.reason().strip())) throw new ResponseStatusException(HttpStatus.CONFLICT);
        return new Grant(trip,body.version()+1,body.active(),body.accountId(),body.profileId());
    }

    private void requireOriginAndToken(HttpServletRequest req) {
        var session=req.getSession(false);
        String token=req.getHeader("X-Store-Manager-CSRF");
        if (!origin.equals(req.getHeader("Origin")) || session==null || token==null
                || !token.equals(session.getAttribute(CSRF))) throw denied();
    }

    record TripChoice(long id,String code,String route,String date) {}

    @GetMapping("/lookup")
    TripChoice lookup(@RequestParam String code,jakarta.servlet.http.HttpServletResponse response) {
        administrator();
        response.setHeader("Cache-Control","no-store");
        if(!code.matches("[A-Za-z0-9_-]{1,50}")) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        URI uri=URI.create("http://127.0.0.1:"+port+"/internal/v1/manager-trips/"+installation+"/"+tenant+"/by-code/"+code);
        var request=HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(3))
                .header("Authorization","Bearer "+lookupToken).GET().build();
        try {
            var result=http.send(request,HttpResponse.BodyHandlers.ofInputStream());
            try(var body=result.body()) {
                if(result.statusCode()==404) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
                if(result.statusCode()!=200) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
                byte[] bytes=body.readNBytes(4097);
                if(bytes.length>4096) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
                var trip=new com.fasterxml.jackson.databind.ObjectMapper().readValue(bytes,TripChoice.class);
                if(trip.id()<=0 || !code.equals(trip.code()) || trip.route()==null || trip.date()==null)
                    throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
                return trip;
            }
        } catch(InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        } catch(java.io.IOException e) { throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE); }
    }

    private void verifyTrip(long trip) {
        URI uri=URI.create("http://127.0.0.1:"+port+"/internal/v1/manager-trips/"+installation+"/"+tenant+"/"+trip);
        var request=HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(3))
                .header("Authorization","Bearer "+lookupToken).GET().build();
        try {
            var result=http.send(request,HttpResponse.BodyHandlers.discarding());
            if (result.statusCode()==404) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            if (result.statusCode()!=204) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        } catch (java.io.IOException e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        }
    }

    @ExceptionHandler(ResponseStatusException.class)
    org.springframework.http.ResponseEntity<Void> deniedOrUnavailable(ResponseStatusException error) {
        return org.springframework.http.ResponseEntity.status(error.getStatusCode()).build();
    }

    @ExceptionHandler(org.springframework.http.converter.HttpMessageNotReadableException.class)
    org.springframework.http.ResponseEntity<Void> malformed() {
        return org.springframework.http.ResponseEntity.badRequest().build();
    }
}
