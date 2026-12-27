"""Only for RealStoreManagerIT's two disposable loopback services."""
import sys
from pathlib import Path
import json
import urllib.request
import urllib.error

headers={"Origin":"https://store.test","X-Forwarded-Proto":"https","Content-Type":"application/json"}
opener=urllib.request.build_opener(urllib.request.ProxyHandler({}))
base = 'http://127.0.0.1:18189/api'
def call(path, expected, data=None):
    req=urllib.request.Request(base+path,headers=headers,data=json.dumps(data).encode() if data is not None else None)
    try:
        r=opener.open(req,timeout=8)
    except urllib.error.HTTPError as e:
        r=e
    with r:
        assert r.status==expected,(path,r.status,expected,r.read(256) if r.status>=400 else b'')
        return r.headers,json.loads(r.read() or b'null')
# Transparent loopback TCP relay allows stopping only the Manager connection.
# Request bodies and responses are generated exclusively by the real services.
if sys.argv[1] in ('granted','revoked','credentials','refresh-session'):
    import socket, socketserver, threading, select
    class Relay(socketserver.BaseRequestHandler):
        def handle(self):
            with socket.create_connection(('127.0.0.1',18190),timeout=4) as upstream:
                while True:
                    ready,_,_=select.select([self.request,upstream],[],[],5)
                    if not ready: return
                    for peer in ready:
                        block=peer.recv(16384)
                        if not block: return
                        (upstream if peer is self.request else self.request).sendall(block)
    class Listener(socketserver.ThreadingTCPServer):
        allow_reuse_address=True
        daemon_threads=True
    relay=Listener(('127.0.0.1',18192),Relay)
    threading.Thread(target=relay.serve_forever,daemon=True).start()
if sys.argv[1]=='manager-offline-driver':
    call('/auth/login',503,{'username':'driver@example.test','password':'fixture password'})
    print('PASS driver login fails closed while Manager collision check is offline')
    sys.exit(0)
session_file = Path('target/real-manager-session')

def login(username, password, expected=200):
    headers.pop('Cookie', None)
    headers.pop('X-CSRF-Token', None)
    response_headers, body = call('/auth/login', expected, {'username':username,'password':password})
    if expected != 200:
        return
    session = {'Cookie':response_headers['Set-Cookie'].split(';')[0], 'X-CSRF-Token':body['csrfToken']}
    headers.update(session)
    return session

if sys.argv[1] == 'refresh-session':
    new = login('fixture-manager', 'replacement fixture password')
    session_file.write_text(new['Cookie'] + '\n' + new['X-CSRF-Token'])
    sys.exit(0)

def check_mail(spool, address, purpose):
    import time
    file = spool / address
    for _ in range(50):
        if file.exists():
            text = file.read_text()
            if text.startswith('https://store.test/login?' + purpose + '#'):
                return text.splitlines()[0].split('#', 1)[1]
        time.sleep(.1)
    raise AssertionError('Expected fixture message was missing')

if sys.argv[1] in ('negative-issue', 'negative-consume'):
    spool = Path(sys.argv[2])
    if sys.argv[1] == 'negative-issue':
        (spool / 'buyer-recovery@example.test').unlink(missing_ok=True)
        call('/auth/recovery/request', 202, {'username':'fixture-new-buyer'})
        check_mail(spool, 'buyer-recovery@example.test', 'reset')
    else:
        reset = check_mail(spool, 'buyer-recovery@example.test', 'reset')
        call('/auth/recovery/reset', 400, {'token':reset,'newPassword':'rejected fixture password'})
        print('PASS reset denied for', sys.argv[3], 'credential')
    sys.exit(0)

if sys.argv[1] == 'credentials':
    spool = Path(sys.argv[2])
    call('/auth/recovery/request', 202, {'username':'fixture-new-buyer'})
    call('/auth/recovery/request', 202, {'username':'unknown-fixture'})
    call('/auth/recovery/request', 202, {'username':'fixture-driver'})
    for username, old, address, role in (
        ('fixture-new-buyer', 'disposable fixture password', 'buyer-recovery@example.test', 'CUSTOMER'),
        ('fixture-driver', 'fixture password', 'driver-recovery@example.test', 'DRIVER'),
        ('fixture-manager', 'fixture password', 'manager-recovery@example.test', 'MANAGER'),
    ):
        previous = login(username, old)
        original = call('/auth/profile', 200)[1]
        assert original['role'] == role and original['canChangePassword'] and not original['emailVerified']
        current = login(username, old)
        change = {'currentPassword':old,'newPassword':'changed fixture password'}
        del headers['X-CSRF-Token']
        call('/auth/profile/password', 403, change)
        headers.update(current)
        call('/auth/profile/password', 403, dict(change, currentPassword='wrong fixture password'))
        call('/auth/profile/password', 204, change)
        headers.update(previous)
        call('/auth/session', 401)
        login(username, old, 401)
        active = login(username, change['newPassword'])
        call('/auth/profile/email', 202, {'email':address,'currentPassword':change['newPassword']})
        verify = check_mail(spool, address, 'verify')
        # A verification token cannot be used as a reset token or in another signed-in account.
        call('/auth/recovery/reset', 400, {'token':verify,'newPassword':'replacement fixture password'})
        login('fixture-planner', 'fixture password')
        call('/auth/profile/email/verify', 400, {'token':verify})
        headers.update(active)
        call('/auth/profile/email/verify', 204, {'token':verify})
        login(username, change['newPassword'])
        call('/auth/profile/email/verify', 400, {'token':verify})
        profile = call('/auth/profile', 200)[1]
        assert profile['emailVerified'] and profile['email'] == address
        call('/auth/recovery/request', 202, {'username':username})
        reset = check_mail(spool, address, 'reset')
        if original['role'] == 'DRIVER':
            from concurrent.futures import ThreadPoolExecutor

            def compete(_):
                data = json.dumps({'token':reset,'newPassword':'replacement fixture password'}).encode()
                req = urllib.request.Request(base + '/auth/recovery/reset', headers=headers, data=data)
                try:
                    response = opener.open(req, timeout=8)
                except urllib.error.HTTPError as error:
                    response = error
                with response:
                    return response.status

            with ThreadPoolExecutor(max_workers=2) as pool:
                assert sorted(pool.map(compete, range(2))) == [204, 400]
        else:
            call('/auth/recovery/reset', 204, {'token':reset,'newPassword':'replacement fixture password'})
        call('/auth/session', 401)
        call('/auth/recovery/reset', 400, {'token':reset,'newPassword':'replacement fixture password'})
        login(username, change['newPassword'], 401)
        login(username, 'replacement fixture password')
        print('PASS HR credentials, CSRF, ownership, email delivery, replay and session reset', original['role'])
    login('manager@example.test', 'replacement fixture password')
    login('legacy-buyer@example.test', 'fixture password')
    login('fixture-new-buyer', 'replacement fixture password')
    rate_payload = {'currentPassword':'wrong fixture password','newPassword':'third fixture password'}
    call('/auth/profile/password', 403, rate_payload)
    call('/auth/profile/password', 403, rate_payload)
    call('/auth/profile/password', 429, rate_payload)
    assert not (spool / 'driver@example.test').exists()
    print('PASS HR reauthentication quota and optional recovery email')
    sys.exit(0)
if sys.argv[1]=='granted':
    call('/auth/customer/register',201,{'username':'fixture-new-buyer','password':'disposable fixture password',
        'confirmation':'disposable fixture password','fullName':'New buyer','phone':'0901234567','deliveryAddress':'Fixture address'})
    for username,password in [('legacy-buyer@example.test','fixture password'),('fixture-new-buyer','disposable fixture password')]:
        login=call('/auth/login',200,{'username':username,'password':password})
        assert login[1]['user']['role']=='CUSTOMER_PENDING'
        headers.update({'Cookie':login[0]['Set-Cookie'].split(';')[0],'X-CSRF-Token':login[1]['csrfToken']})
        profile=call('/auth/profile',200)[1]
        assert (profile['username'],profile['status'],profile['emailVerified'])==(username,'PENDING',False)
        if username=='fixture-new-buyer': assert profile['email'] is None
        call('/customer/v1/order-requests',403,{})
        del headers['Cookie'],headers['X-CSRF-Token']
    print('PASS legacy and new username logins through Store and HR, optional email and pending order denial')
    planner=call('/auth/login',200,{'username':'fixture-planner','password':'fixture password'})
    headers.update({'Cookie':planner[0]['Set-Cookie'].split(';')[0],'X-CSRF-Token':planner[1]['csrfToken']})
    options=call('/store/driver-planning/search',200,{'term':'Fixture','after':0})[1]['drivers']
    option,=options
    assert set(option)=={'profileId','displayName','employeeNumber'} and option['employeeNumber']=='FIX-DR1'
    selection=call('/store/driver-planning/resolve',200,{'profileId':option['profileId']})[1]
    trip={'deliveryCode':'PICKER-FIXTURE','deliveryDate':'2026-01-15','vehicleId':1,'driverCode':option['displayName'],
          'driverProfileId':option['profileId'],'selectedDriver':selection['driverId'],
          'allocations':[{'customerId':1,'productId':1,'allocatedQuantity':2,'expectedUnitPrice':47200,'expectedCollectionAmount':0}]}
    saved=call('/store/deliveries',200,trip)[1]
    detail=call('/store/deliveries/'+str(saved['id']),200)[1]
    assert detail['driverCode']==option['displayName'] and detail['expectedTotalSalesAmount']==94400 and detail['expectedTotalCollectionAmount']==0
    print('PASS real planner search, resolve, create and read verified driver with planned sales 94400 and collection 0')
    del headers['Cookie'],headers['X-CSRF-Token']
    driver=call('/auth/login',200,{'username':'driver@example.test','password':'fixture password'})
    assert driver[1]['user']['role']=='DRIVER'
    headers.update({'Cookie':driver[0]['Set-Cookie'].split(';')[0],'X-CSRF-Token':driver[1]['csrfToken']})
    driver_profile=call('/auth/profile',200)[1]
    assert driver_profile['username']=='driver@example.test' and driver_profile['role']=='DRIVER'
    draft=call('/store/driver-work/stops/1',200)[1]
    assert draft['stop']['status']=='DRAFT'
    product=draft['items'][0]['product_id']
    payload={'deliveryId':1,'version':0,'idempotencyKey':'00000000-0000-4000-8000-000000000017',
             'items':[{'productId':product,'deliveredQty':10,'exchangedQty':1,'returnedQty':2}],
             'payments':[{'method':'CASH','amount':50}],'discrepancyReason':'Fixture cash short'}
    result=call('/store/driver-work/confirm',200,payload)[1]
    assert result==call('/store/driver-work/confirm',200,payload)[1]
    assert result['salesAmount']==7*draft['items'][0]['expected_unit_price']
    del headers['Cookie'],headers['X-CSRF-Token']
    login = call('/auth/login',200,{'username':'manager@example.test','password':'fixture password'})
    assert login[1]['user']['role']=='MANAGER'
    alias=call('/auth/login',200,{'username':'fixture-manager','password':'fixture password'})
    assert alias[1]['user']==login[1]['user']
    cookie = alias[0]['Set-Cookie'].split(';')[0]
    headers.update({'Cookie':cookie,'X-CSRF-Token':alias[1]['csrfToken']})
    profile=call('/auth/profile',200)[1]
    assert (profile['username'],profile['role'])==('fixture-manager','MANAGER')
    session_file.touch(mode=0o600,exist_ok=False)
    session_file.write_text(cookie+'\n'+alias[1]['csrfToken'])
cookie,csrf=session_file.read_text().splitlines()
headers.update({'Cookie':cookie,'X-CSRF-Token':csrf})
path='/store/manager-work/trips/1/stops'
if sys.argv[1]=='revoked':
    call(path,403)
    call(path+'/1/approve',403,{'reconciliationVersion':2})
elif sys.argv[1]=='outage':
    call(path,503)
    session_file.unlink()
else:
    call('/store/manager-work/trips/2/stops',403)
    assert call("/store/manager-work/trips",200)[1]["trips"][0]["delivery_code"]=="DEL-2026-0001"
    assert call(path,200)[1][0]['id']==1
    detail=path+'/1'
    call(detail+'/reject',200,{'reconciliationVersion':1,'reason':'fixture rejected'})
    price={'version':1,'productId':product,'unitPriceSnapshot':120,'reason':'fixture corrected'}
    call(detail+'/price',200,price)
    call(detail+'/price',409,price)
    call(detail+'/approve',200,{'reconciliationVersion':2,'note':'fixture approved'})
    r=call(detail,200)[1]['reconciliation']
    assert (r['review_status'],r['payment_status'],r['paid_amount'])==('APPROVED','UNDERPAID',50)
print('PASS real Store HTTP',sys.argv[1])
