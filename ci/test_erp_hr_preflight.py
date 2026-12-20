import hashlib,io,json,os,pathlib,runpy,sys,tempfile,unittest,zipfile
from unittest.mock import patch
base=pathlib.Path(__file__).resolve().parent
x=(base/'Jenkinsfile.erp-hr-preflight').read_text()
code=compile(x[x.index("import hashlib"):x.index("\nPY\n")],str(base/'Jenkinsfile.erp-hr-preflight'),"exec")
sha="c"*40
class Preflight(unittest.TestCase):
  def execute(self, *, kind="be", conclusion="success", head="main", event="push", extra=False, corrupt=False, mismatch=False, expired=False):
    name=f"erp-hr-{kind}-{sha}"
    fn=name+(".jar" if kind=="be" else ".tar.gz")
    repo="erp" if kind=="be" else "erp-ui"
    payload=b"test-only artifact bytes"
    payloadhash=hashlib.sha256(payload).hexdigest()
    output=io.BytesIO()
    with zipfile.ZipFile(output,"w") as z:
      z.writestr(fn,payload)
      z.writestr("SHA256SUMS",f"{'f'*64 if corrupt else payloadhash}  {fn}\n")
      if extra: z.writestr("unexpected",b"")
    archive=output.getvalue()
    expected=hashlib.sha256(archive).hexdigest()
    routes={f"/workflows/hr-{kind}-ci.yml":{"id":12},"/runs/456":{"workflow_id":12,"head_sha":sha,"head_branch":head,"event":event,"status":"completed","conclusion":conclusion,"head_repository":{"full_name":f"noname163/{repo}"}},
      "/runs/456/artifacts?per_page=100":{"artifacts":[{"id":789,"name":name,"expired":expired,"size_in_bytes":len(archive),"digest":"sha256:"+("a"*64 if mismatch else expected)}]},
      "/artifacts/789/zip":archive}
    def get(request,timeout):
      self.assertIn("Authorization",request.unredirected_hdrs)
      self.assertNotIn("Authorization",request.headers)
      prefix=f"https://api.github.com/repos/noname163/{repo}/actions"
      self.assertTrue(request.full_url.startswith(prefix))
      value=routes[request.full_url[len(prefix):]]
      return io.BytesIO(value if isinstance(value,bytes) else json.dumps(value).encode())
    with tempfile.TemporaryDirectory() as temp:
      old=os.getcwd()
      os.chdir(temp)
      try:
        with patch.dict(os.environ,{"COMPONENT":kind,"RUN_ID":"456","COMMIT_SHA":sha,"GH_TOKEN":"fixture"}),patch("urllib.request.urlopen",new=get):
          exec(code,{})
        self.assertEqual(pathlib.Path(fn).read_bytes(),payload)
      finally: os.chdir(old)
  def test_be(self): self.execute()
  def test_fe(self): self.execute(kind="fe")
  def test_failed(self):
    with self.assertRaisesRegex(SystemExit,"not an exact"): self.execute(conclusion="failure")
  def test_non_main(self):
    with self.assertRaisesRegex(SystemExit,"not an exact"): self.execute(head="develop")
  def test_pr(self):
    with self.assertRaisesRegex(SystemExit,"not an exact"): self.execute(event="pull_request")
  def test_bad_payload(self):
    with self.assertRaisesRegex(SystemExit,"Payload checksum"): self.execute(corrupt=True)
  def test_bad_archive(self):
    with self.assertRaisesRegex(SystemExit,"archive checksum"): self.execute(mismatch=True)
  def test_bad_archive_entry(self):
    with self.assertRaisesRegex(SystemExit,"Unexpected archive entries"): self.execute(extra=True)
  def test_expired(self):
    with self.assertRaisesRegex(SystemExit,"unexpired"): self.execute(expired=True)
unittest.main()
