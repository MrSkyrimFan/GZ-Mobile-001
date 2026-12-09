import json,sys,pathlib,zipfile,hashlib,re,xml.etree.ElementTree as ET,collections
def inspect(spec):
 folder=pathlib.Path(spec['folder']);names=spec['names'];csv=','.join(names)+'\n'
 def openz(file):
  p=folder/file;m=json.loads(p.with_suffix('.metadata.json').read_text());b=p.read_bytes()
  assert len(b)==m['size'];assert hashlib.sha256(b).hexdigest()==m['sha'];z=zipfile.ZipFile(p)
  assert z.testzip() is None;assert len(z.namelist())==len(set(z.namelist()));return z,m
 inputs,im=openz('inputs.zip');read=lambda z,n:z.read(n).decode()
 assert read(inputs,'application-tree.txt')==spec['tree']+'\n'
 assert read(inputs,'pilot-checkout.txt')==spec['check']+'\n'
 assert read(inputs,'precheck-methods.csv')==csv
 manifest={n:h for h,n in (l.split() for l in read(inputs,'apks.sha256').splitlines())};assert set(manifest)=={'app.apk','test.apk'}
 apks={};sig={}
 for name in ['app','test']:
  data=inputs.read(name+'.apk');h=hashlib.sha256(data).hexdigest();assert h==manifest[name+'.apk'];apks[name]={'bytes':len(data),'sha256':h}
  report=read(inputs,name+'-signature.txt')
  assert 'Verified using v2 scheme (APK Signature Scheme v2): true' in report
  assert 'Number of signers: 1' in report
  certificates=re.findall(r'^Signer #1 certificate SHA-256 digest: ([0-9a-f]{64})$',report,re.M);assert len(certificates)==1
  sig[name]=certificates[0]
 assert sig['app']==sig['test']
 result={'app':spec['app'],'tree':spec['tree'],'check':spec['check'],'inputs':{'id':im['id'],'sha256':im['sha'],'bytes':im['size']},'apks':apks,'signer':sig['app'],'apis':[]}
 for api in [29,35]:
  z,meta=openz('api'+str(api)+'.zip')
  for name,expected in {'application-tree.txt':spec['tree']+'\n','checkout.txt':spec['check']+'\n','api-level.txt':str(api)+'\n','heap.txt':('256m' if api==29 else '192m')+'\n','methods.csv':csv}.items():assert read(z,name)==expected,(api,name)
  for name in ['ordinary.exit-code.txt','ordinary.capture-exit-code.txt','ordinary.guest-exit-proof.txt']:assert read(z,name)=='0\n',(api,name)
  if api==35:assert read(z,'guest-terminal.txt')=='0\n'
  assert read(z,'apks.sha256')==''.join(manifest[n]+'  pilot-input/'+n+'\n' for n in ['app.apk','test.apk'])
  for name in ['app','test']:
   assert read(z,name+'-signature.txt')==read(inputs,name+'-signature.txt')
   assert read(z,name+'-install.txt').strip().endswith('Success')
  root=ET.fromstring(z.read('ordinary/TEST-android-shard.xml'));assert root.tag=='testsuite'
  assert int(root.attrib['tests'])==len(names);assert int(root.attrib['skipped'])==0
  cases=root.findall('testcase');ids=[c.attrib['classname']+'#'+c.attrib['name'] for c in cases]
  assert len(ids)==len(names) and set(ids)==set(names)
  raw=read(z,'ordinary.instrumentation.txt');events=[];item={};key=None
  for line in raw.splitlines():
   if line.startswith('INSTRUMENTATION_STATUS: '):
    key,value=line[len('INSTRUMENTATION_STATUS: '):].split('=',1);item[key]=value
   elif line.startswith('INSTRUMENTATION_STATUS_CODE: '):
    item['status']=int(line.split(': ',1)[1]);events.append(item);item={};key=None
   elif key is not None:item[key]+='\n'+line
  starts=[e for e in events if e['status']==1];completed=[e for e in events if e['status']!=1]
  def identity(e):return e['class']+'#'+e['test']
  assert len(starts)==len(names) and set(map(identity,starts))==set(names)
  assert len(completed)==len(names) and set(map(identity,completed))==set(names)
  for e in events:assert int(e['numtests'])==len(names) and 1<=int(e['current'])<=len(names)
  assert sorted(int(e['current']) for e in starts)==list(range(1,len(names)+1))
  assert sorted(int(e['current']) for e in completed)==list(range(1,len(names)+1))
  assert re.search(r'^INSTRUMENTATION_CODE: -1\s*$',raw,re.M)
  if api==35:assert 'GZ_SHARD_INSTRUMENTATION_EXIT=0' in raw
  failedExpected=spec.get('expectedFailures',{}).get(str(api),[])
  if not failedExpected:
   assert root.attrib['failures']=='0' and root.attrib['errors']=='0'
   assert all(len(c)==0 for c in cases);assert all(e['status']==0 for e in completed)
   assert re.search(r'^OK \('+str(len(names))+r' tests?\)\s*$',raw,re.M)
  else:
   assert root.attrib['failures']==str(len(failedExpected)) and root.attrib['errors']=='1'
   assert set(identity(e) for e in completed if e['status']==-2)==set(failedExpected)
   assert all(e['status']==0 for e in completed if identity(e) not in failedExpected)
   assert set(c.attrib['classname']+'#'+c.attrib['name'] for c in cases if c.find('failure') is not None)==set(failedExpected)
   assert all(len(c)==0 for c in cases if c.attrib['classname']+'#'+c.attrib['name'] not in failedExpected)
   assert 'Tests run: '+str(len(names))+',  Failures: '+str(len(failedExpected)) in raw
  item={'api':api,'artifact':meta['id'],'zipBytes':meta['size'],'zipSha256':meta['sha'],'suite':root.attrib,'elapsed':re.findall(r'^Time: (.+)$',raw,re.M),'starts':len(starts),'completed':len(completed),'passed':[identity(e) for e in completed if e['status']==0],'failed':[{'method':identity(e),'status':e['status'],'stack':e.get('stack','')} for e in completed if e['status']!=0],'suiteErrors':[{'tag':c.tag,'attributes':c.attrib,'text':c.text} for c in root if c.tag!='testcase']}
  result['apis'].append(item)
 folder.joinpath('verified-receipts.json').write_text(json.dumps(result,indent=2));print(json.dumps(result))
for spec in json.loads(sys.argv[1]):inspect(spec)
