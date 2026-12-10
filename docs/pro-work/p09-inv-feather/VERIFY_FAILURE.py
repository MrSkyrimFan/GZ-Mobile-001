"""Audit failed run receipts without changing or treating them as passing."""
import importlib.util,json,re,xml.etree.ElementTree as ET
from collections import Counter
from pathlib import Path
p=Path(__file__).parent
s=importlib.util.spec_from_file_location('verified',p/'VERIFIER.py');v=importlib.util.module_from_spec(s);s.loader.exec_module(v)
c=json.loads((p/'CONFIG.json').read_text());inputs=json.loads((p/'INPUTS.json').read_text())
for key in ('run','application','applicationTree','check','selectors'):v.require(c[key]==inputs[key],key)
out={'run':c['run'],'application':c['application'],'applicationTree':c['applicationTree'],'check':c['check'],'apis':{}}
for api in ('29','35'):
 a=v.Archive(p/('api'+api+'.zip'),c['artifacts']['api'+api]);z=a.zip
 for name,value in [('checkout.txt',c['check']),('application-tree.txt',c['applicationTree']),('api-level.txt',api),('heap.txt','256m' if api=='29' else '192m')]:v.require(a.text(name).strip()==value,name)
 v.require(a.text('methods.csv').strip().split(',')==c['selectors'],'selectors')
 v.require(v.hash_manifest(a.text('apks.sha256'))=={k:x['sha256'] for k,x in inputs['apks'].items()},'APKs')
 for name in ('app-signature.txt','test-signature.txt'):v.require(v.signature(a.text(name))==inputs['singleMatchingV2Signer'],'signer')
 packages=a.text('packages.txt').strip().splitlines();v.require(len(packages)==3,'packages')
 app,test,runner=packages
 v.require(app.startswith('com.greenezone.gzphotoeditor.phonetest.v') and test==app+'.test' and runner==test+'/androidx.test.runner.AndroidJUnitRunner','runner')
 for package in (app,test):v.require(package+': absent' in a.text('preinstall-package-absence.txt'),'fresh installation')
 for name in ('app-install.txt','test-install.txt'):v.require(re.search(r'^Success\s*$',a.text(name),re.M),'install')
 if api=='29':
  for package in (app,test):v.require('Package verifier '+package+': Success' in a.text('pre-instrumentation-dex-verification.txt'),'dex')
 else:v.require(runner in a.text('launch-readiness.txt'),'launch readiness')
 for name in ('ordinary.exit-code.txt','ordinary.capture-exit-code.txt','ordinary.guest-exit-proof.txt'):v.require(a.text(name).strip()=='0','capture completion')
 if api=='35':v.require(a.text('guest-terminal.txt')=='0\n','durable terminal')
 raw=a.text('ordinary.instrumentation.txt');fields={};starts=[];ends={};active=set()
 for line in raw.splitlines():
  if line.startswith('INSTRUMENTATION_STATUS: '):
   key,sep,val=line[len('INSTRUMENTATION_STATUS: '):].partition('=')
   if sep:fields[key]=val
  elif line.startswith('INSTRUMENTATION_STATUS_CODE: '):
   code=int(line.split(': ',1)[1])
   if 'class' in fields or 'test' in fields:
    identity=fields['class']+'#'+fields['test'];v.require(int(fields.get('numtests','8'))==8,'count')
    if code==1:
     v.require(identity not in starts,'duplicate start');starts.append(identity);active.add(identity)
    elif code==2:v.require(identity in active,'progress')
    else:
     v.require(code in (0,-2) and identity in active and identity not in ends,'end');active.remove(identity);ends[identity]=code
   fields={}
 v.require(not active and Counter(starts)==Counter(c['selectors']) and set(ends)==set(c['selectors']),'exact inventory')
 passed=[i for i,code in ends.items() if code==0];failed=[i for i,code in ends.items() if code==-2]
 v.require(len(passed)==4 and all('#feather' in i for i in passed),'carried methods')
 v.require(len(failed)==4 and all('#invertedFeather' in i for i in failed),'affected methods')
 v.require(re.findall(r'^INSTRUMENTATION_CODE: (-?\d+)\s*$',raw,re.M)==['-1'],'terminal')
 v.require('Tests run: 8,  Failures: 4' in raw and 'FAILURES!!!' in raw,'failure summary')
 xml=ET.fromstring(a.text('ordinary/TEST-android-shard.xml'));cases=list(xml.iter('testcase'))
 v.require(xml.attrib=={'name':'Android ordinary shard','tests':'8','errors':'1','failures':'4','skipped':'0'},'JUnit summary')
 v.require(Counter(x.attrib['classname']+'#'+x.attrib['name'] for x in cases)==Counter(c['selectors']),'JUnit inventory')
 for x in cases:
  identity=x.attrib['classname']+'#'+x.attrib['name'];fail=x.find('failure')
  if identity in passed:v.require(len(x)==0,'passed case')
  else:
   v.require(fail is not None and len(x)==1 and 'assertIsNotSelected' in fail.text and 'ProMaskedDonorTest.kt:2113' in fail.text,'common failure')
 diagnostic=xml.findtext('system-err');v.require(diagnostic=='Successful runner summary does not match completed tests: []','JUnit diagnostic')
 out['apis'][api]={'archive':a.receipt,'sourceTreeSelectorsApksSigner':'EXACT','freshInstall':'VERIFIED','completionCaptureGuest':'ZERO','durableTerminal':'ZERO' if api=='35' else 'N/A','heap':a.text('heap.txt').strip(),'rawStartsAndEnds':'EXACT','passed':passed,'failed':failed,'failures':4,'errors':1,'skips':0,'junitDiagnostic':diagnostic,'seconds':float(re.findall(r'^Time:\s*([0-9.]+)\s*$',raw,re.M)[-1]),'failure':'All four new methods fail assertIsNotSelected at line2113 after exact expected normal-mask commit. Selected key absent in node.'}
(p/'FAILURE.json').write_text(json.dumps(out,indent=2)+'\n')
print(json.dumps(out,indent=2))
