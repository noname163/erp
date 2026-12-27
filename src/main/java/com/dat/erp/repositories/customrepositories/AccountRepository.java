package com.dat.erp.repositories.customrepositories;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import com.dat.erp.entities.Account;

@Repository
public interface AccountRepository extends JpaRepository<Account, Long> {
    Optional<Account> findByEmail(String email);

    @Query("""
            select a from Account a
            left join fetch a.role
            left join fetch a.userProfile p
            left join fetch p.department
            where lower(a.email) = :canonicalEmail
            """)
    List<Account> findDriverCandidatesByEmail(@Param("canonicalEmail") String canonicalEmail);

    @Query("""
            select a from Account a
            left join fetch a.role
            left join fetch a.userProfile p
            left join fetch p.department
            where a.storeUsername = :username
            """)
    Optional<Account> findStoreAccountByUsername(@Param("username") String username);

    @Query("""
            select a from Account a
            left join fetch a.role
            left join fetch a.userProfile p
            left join fetch p.department
            where a.id = :accountId
            """)
    Optional<Account> findDriverCandidateById(@Param("accountId") Long accountId);

    @Query("""
            select a from Account a join fetch a.role join fetch a.userProfile p join fetch p.department d
            where a.companyCode=:company and p.id=:profileId and d.code=:department
            and d.isDeleted=false and d.status=com.dat.erp.constants.CommonStatus.ACTIVATE
            """)
    List<Account> assignmentCandidates(@Param("company") String company, @Param("department") String department,
                                       @Param("profileId") Long profileId);

    @Query("""
        select distinct p.id from Account a join a.userProfile p join p.department d
        where a.companyCode=:company and p.companyCode=:company and d.companyCode=:company and d.code=:department
          and d.status=com.dat.erp.constants.CommonStatus.ACTIVATE and d.isDeleted=false
          and a.isDeleted=false and a.isActive=true and a.storeDriverEnabled=true
          and p.isActive=true and p.isDeleted=false and p.id>:after
          and (:term='' or locate(:term,lower(concat(coalesce(p.lastName,''),' ',coalesce(p.firstName,''))))>0
            or locate(:term,lower(coalesce(p.employeeNumber,'')))>0)
        order by p.id
        """)
    List<Long> searchDispatchProfiles(@Param("company") String company,@Param("department") String department,
        @Param("term") String term,@Param("after") long after,org.springframework.data.domain.Pageable page);

    @Query("""
            select a from Account a join fetch a.role r join fetch a.userProfile p join fetch p.department d
            where a.companyCode=:company and p.companyCode=:company and d.companyCode=:company
              and d.code=:department and d.isDeleted=false and d.status=com.dat.erp.constants.CommonStatus.ACTIVATE
              and r.code=:role and a.isDeleted=false and p.isDeleted=false
              and (a.storeDriverOnly=true or a.storeDriverEnabled=true) and p.id>:after
              and (locate(:term,lower(concat(coalesce(p.lastName,''),' ',coalesce(p.firstName,''))))>0
                or locate(:term,lower(coalesce(p.employeeNumber,'')))>0
                or locate(:term,lower(coalesce(a.storeUsername,a.email,'')))>0)
            order by p.id
            """)
    List<Account> listStoreDriverAccounts(@Param("company") String company, @Param("department") String department,
            @Param("role") String role, @Param("term") String term, @Param("after") long after,
            org.springframework.data.domain.Pageable page);

    Optional<Account> findByCode(String code);

    List<Account> findAllByCodeIn(Collection<String> codes);

    @Query("""
            select a
            from Account a
            left join fetch a.role
            left join fetch a.userProfile
            where a.email = :email
            """)
    Optional<Account> findByEmailWithRoleAndUserProfile(@Param("email") String email);

    @Query("""
            select a
            from Account a
            left join fetch a.role
            left join fetch a.userProfile up
            left join fetch up.department
            where a.code = :code
            """)
    Optional<Account> findByCodeWithRoleAndUserProfileAndDepartment(@Param("code") String code);

    @Query("""
            select distinct a
            from Account a
            left join fetch a.userProfile up
            where a.code in :codes
            """)
    List<Account> findAllByCodeInWithUserProfile(@Param("codes") Collection<String> codes);
}
