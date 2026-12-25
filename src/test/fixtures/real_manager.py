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
        assert r.status==expected,(path,r.status,expected)
        return r.headers,json.loads(r.read() or b'null')
session_file = Path('target/real-manager-session')
if sys.argv[1]=='granted':
    login = call('/auth/login',200,{'username':'manager@example.test','password':'fixture password'})
    assert login[1]['user']['role']=='MANAGER'
    cookie = login[0]['Set-Cookie'].split(';')[0]
    session_file.touch(mode=0o600,exist_ok=False)
    session_file.write_text(cookie+'\n'+login[1]['csrfToken'])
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
    assert call(path,200)[1][0]['id']==1
    detail=path+'/1'
    call(detail+'/reject',200,{'reconciliationVersion':1,'reason':'fixture rejected'})
    price={'version':1,'productId':1,'unitPriceSnapshot':120,'reason':'fixture corrected'}
    call(detail+'/price',200,price)
    call(detail+'/price',409,price)
    call(detail+'/approve',200,{'reconciliationVersion':2,'note':'fixture approved'})
    r=call(detail,200)[1]['reconciliation']
    assert (r['review_status'],r['payment_status'],r['paid_amount'])==('APPROVED','UNDERPAID',50)
print('PASS real Store HTTP',sys.argv[1])
