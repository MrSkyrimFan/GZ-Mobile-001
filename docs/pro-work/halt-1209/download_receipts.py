import json,sys,pathlib,urllib.request,hashlib,zipfile,concurrent.futures
def fetch(p):
 folder=pathlib.Path(p['folder']);folder.mkdir(parents=True,exist_ok=True);out=folder/p['file']
 assert not out.exists(), 'Receipt already exists'
 h=hashlib.sha256();n=0
 with urllib.request.urlopen(p['url'],timeout=90) as r, out.open('xb') as f:
  while True:
   b=r.read(1024*1024)
   if not b: break
   f.write(b);h.update(b);n+=len(b)
 assert n==p['size'], (n,p['size'])
 assert h.hexdigest()==p['sha'], 'digest mismatch'
 with zipfile.ZipFile(out) as z:
  assert z.testzip() is None
  assert len(z.namelist())==len(set(z.namelist()))
 m={k:p[k] for k in ['id','size','sha']};out.with_suffix('.metadata.json').write_text(json.dumps(m,indent=2)+'\n')
 return {'file':p['file'],**m}
with concurrent.futures.ThreadPoolExecutor(max_workers=3) as pool:
 for result in pool.map(fetch,json.loads(sys.argv[1])):print(json.dumps(result))
