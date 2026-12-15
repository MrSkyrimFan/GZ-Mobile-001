"""Read one complete joint S03 input and the three original artifact ZIP files beside this script."""
import hashlib
import json
import re
import shutil
import tempfile
import zipfile
import xml.etree.ElementTree as ET
from datetime import datetime
from pathlib import Path
from VERIFY_APK import verify_apk
import VERIFY_PUB as pub
from VERIFY_PUB import Archive, need, digest, signature_receipt, raw_method, zero, hashes

root = Path(__file__).resolve().parent
pre = json.loads((root/'CHECK.json').read_text())
meta = json.loads((root/'RUN.json').read_text())
run = meta["run"]
for key, value in pre["pins"].items():
    need(getattr(pub,key) == value, "reader pin mismatch: "+key)
need(run["event"] == "push" and run["run_attempt"] == 1 and run["head_sha"] == pub.CHECK
     and run["head_branch"] == pre["branch"] and run["head_commit"]["tree_id"] == pub.CHECK_TREE,
     "run/check binding")
pkg = "com.greenezone.gzphotoeditor.phonetest.v29"
methods = pre["selectors"]["context"]
need(methods == [
    "com.greenezone.gzphotoeditor.ProRepairStrengthUiTest#selectedHealStrengthKeepsFrozenPixelsThroughRefusalAndRecovery",
    "com.greenezone.gzphotoeditor.ProRepairStrengthUiTest#cloneAndMatchPatchDecksEditSelectedFrozenDonorStrength"
]
     and pre["selectors"]["publication"] == [pub.SELECTOR], "selectors")

def save(name,value):
    path = root/name
    path.parent.mkdir(parents=True,exist_ok=True)
    path.write_text(json.dumps(value,sort_keys=True,indent=2)+"\n")

def archive(label):
    spec = meta["artifacts"][label]
    job = meta["jobs"][label]
    mode = "context" if label.startswith("context") else "publication"
    expected_job = "inputs" if label=="input" else f"Pro {mode} API {label[-2:]}"
    expected_archive = ("pilot-signed-inputs-and-shard-plan" if label=="input"
                        else f"pilot-precheck-{mode}-api-{label[-2:]}")
    need(job["name"]==expected_job and job["run_id"]==run["id"] and job["run_attempt"]==1
         and job["head_sha"]==pub.CHECK and job["status"]=="completed", label+" job")
    need(spec["name"]==expected_archive and spec["workflow_run"]["id"]==run["id"] and
         spec["workflow_run"]["head_sha"]==pub.CHECK, label+" artifact association")
    path = root/(label+".zip")
    need(path.stat().st_size == spec["size_in_bytes"] and spec["digest"].startswith("sha256:"), label+" archive size/digest")
    a = Archive(label,path,spec["digest"][7:])
    need(a.zip.testzip() is None, label+" archive CRC")
    return a


def log(label):
    path = root/("INPUT_LOG.txt" if label=="input" else label+"/LOG.txt")
    data = re.sub(r"\x1b\[[0-9;]*m", "", path.read_text())
    need(pub.CHECK in data, label+" checkout log")
    spec = meta["artifacts"][label]
    need("SHA256 digest of uploaded artifact zip is "+spec["digest"][7:] in data and
         "Artifact ID "+str(spec["id"]) in data, label+" archive receipt")
    return data

def signature(a,kind,report):
    receipt = kind+"-signature.txt"
    need(signature_receipt(a,receipt)==[report["certificate_sha256"]], "signer mismatch")
    need("Number of signers: 1\n" in a.text(receipt) and
         "Signer #1 public key SHA-256 digest: "+report["public_key_sha256"]+"\n" in a.text(receipt), "SPKI mismatch")

def inputs():
    a=archive("input")
    need(meta["jobs"]["input"]["conclusion"]=="success","original build did not complete")
    need(a.line("pilot-checkout.txt")==pub.CHECK and a.line("application-tree.txt")==pub.TREE, "build pins")
    for route, names in pre["selectors"].items():
        need(a.text(route+"-methods.csv")==",".join(names)+"\n",route+" inventory")
    reports={}
    with tempfile.TemporaryDirectory(dir=root) as tmp:
        for kind in ("app","test"):
            apk=Path(tmp)/(kind+".apk")
            with a.zip.open(a.prefix+apk.name) as stream, apk.open("wb") as out:
                shutil.copyfileobj(stream,out)
            v=verify_apk(apk,pkg+(".test" if kind=="test" else ""))
            v["file"]=apk.name
            need(v["verified"] and v["signer_count"]==1 and v["signers"][0]["certificate_spki_matches"],"actual v2")
            manifest=v["manifest"]
            need(manifest["min_sdk"]==29 and manifest["target_sdk"]==36,"SDK")
            if kind=="app":
                need(manifest["version_code"]==29 and manifest["version_name"]=="0.12.17","application version")
            signature(a,kind,v)
            reports[kind]=v
        raw=pre["raw"]
        need(len(raw)==len({x["filename"] for x in raw})==11,"RAW inventory")
        need(a.text("raw-fixtures.sha256")=="".join(x["sha"]+"  "+x["filename"]+"\n" for x in raw),"RAW manifest")
        with zipfile.ZipFile(Path(tmp)/"test.apk") as package:
            for item in raw:
                b=package.read("assets/raw_samples/"+item["filename"])
                need(digest(b)==item["sha"] and (not item["bytes"] or len(b)==item["bytes"]), item["filename"])
    for key in ("certificate_sha256","public_key_sha256"):
        need(reports["app"][key]==reports["test"][key], "paired signer")
    pair=[reports[k]["apk_sha256"] for k in ("app","test")]
    need(hashes(a,("app.apk","test.apk"))==pair,"input digests")
    build=log("input")
    need("BUILD SUCCESSFUL" in build and ":app:testDebugUnitTest" in build and
         ":app:assembleDebugAndroidTest" in build and ":app:assembleDebug" in build and "##[error]" not in build,"build completion")
    need(all("app/src/androidTest/assets/raw_samples/"+x["filename"]+": OK" in build for x in raw), "build RAW receipts")
    need(a.line("raw-source.txt")=="run=49195566616 artifact=16710551479 name=pilot-signed-inputs-and-shard-plan","RAW provenance")
    summary={"build":re.findall(r"BUILD SUCCESSFUL in [^\r\n]+",build),"apks":reports,"pair":pair,"raw":raw,
             "archive":a.sha256,"app":pub.APP,"check":pub.CHECK,"applicationTree":pub.TREE,"run":run["id"]}
    save("INPUTS.json",summary)
    a.close()
    return summary

def junit(a,path,expected):
    xml=ET.fromstring(a.read(path))
    need(xml.tag=="testsuite" and [xml.get(k) for k in ("tests","failures","errors","skipped")]==[str(len(expected)),"0","0","0"], path+" totals")
    actual=[x.get("classname")+"#"+x.get("name") for x in xml.iter("testcase")]
    need(actual==expected and not any(x.tag in ("failure","skipped","error") for x in xml.iter()),path+" cases")
    return {"seconds":xml.get("time"),"passes":actual}


def verify_ordinary(a,api):
    need(a.text("methods.csv")==",".join(methods)+"\n","ordinary selector identity")
    for name in ("ordinary.exit-code.txt","ordinary.capture-exit-code.txt","ordinary.guest-exit-proof.txt","context-wrapper.exit-code.txt"):
        zero(a,name)
    need(a.text("runner-status.txt")=="ordinary=0\nrecovery=not-requested\n","ordinary wrapper")
    raw=a.text("ordinary.instrumentation.txt")
    fields={}
    events=[]
    for line in raw.splitlines():
        if line.startswith("INSTRUMENTATION_STATUS: "):
            key,_,v=line[len("INSTRUMENTATION_STATUS: "):].partition("=")
            fields[key]=v
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            need(fields["id"]=="AndroidJUnitRunner" and int(fields["numtests"])==len(methods),"raw runner and count")
            events.append((fields["class"]+"#"+fields["test"],int(fields["current"]),int(line.split(": ")[1])))
            fields={}
    order=[ev[0] for ev in events[::2]]
    need(len(order)==len(methods) and set(order)==set(methods) and
         events==[(m,i,code) for i,m in enumerate(order,1) for code in (1,0)],"raw ordinary pairs")
    need(raw.count("OK (2 tests)")==1 and raw.count("INSTRUMENTATION_CODE: -1")==1,"ordinary summary")
    if api==35:
        need(raw.count("GZ_SHARD_INSTRUMENTATION_START")==1 and raw.count("GZ_SHARD_INSTRUMENTATION_EXIT=0")==1,"API35 raw witnesses")
        durable(a,"")
    result={"raw_events":events,"junit":junit(a,"ordinary/TEST-android-shard.xml",order)}
    base="pro-context/"
    need(a.line(base+"phase-method.txt")==pub.SELECTOR and
         a.text(base+"phase-arguments.txt")=="proContextPhase=seed\nproContextPhase=reopen\n","completed selectors")
    times=[]
    for phase in ("seed","reopen"):
        prefix=base+phase+"/"
        for p in ("launcher.exit-code.txt","capture.exit-code.txt","guest-exit-proof.txt","junit-conversion.exit-code.txt","success-log.exit-code.txt","logcat-clear.exit-code.txt"):
            zero(a,prefix+p)
        if api==35:
            durable(a,prefix)
        pub.raw_method(a.text(prefix+"instrumentation.txt"),phase,"fresh")
        result[phase]=junit(a,prefix+"junit/TEST-pro-context.xml",[pub.SELECTOR])
        times.extend([a.line(prefix+bound+"-utc.txt") for bound in ("started","completed")])
        if phase=="seed":
            times.extend([a.line(base+x+"-utc.txt") for x in ("host-started","host-resumed","force-stopped")])
    stamps=[datetime.fromisoformat(t.replace("Z","+00:00")) for t in times]
    need(stamps==sorted(stamps),"live host chronology")
    result["times"]=times
    seed=a.doc(base+"seed/pro-context-receipt.json")
    fresh=a.doc(base+"reopen/pro-context-result.json")
    chain=a.doc(base+"result.json")
    need(chain["ordinaryMethods"]==len(methods) and chain["externalPhaseInvocations"]==2 and chain["result"]=="passed",
         "completed protocol count")
    pids=[chain[k] for k in ("seedPid","stoppedHostPid","reopenPid")]
    need(len(set(pids))==3 and all(type(p)==int and p>0 for p in pids),"process witnesses")
    need(seed["rootId"]==fresh["rootId"]==chain["rootId"] and seed["seedPid"]==fresh["seedPid"]==pids[0]
         and fresh["reopenPid"]==pids[2] and fresh["targetId"]==pub.GROUP
         and fresh["restoredRevision"]>=seed["rootRevision"] and fresh["finalRevision"]>fresh["restoredRevision"],
         "fresh host identity and revisions")
    need(all(fresh[k] is True for k in ("firstEditWithoutReselection","undoRestored","pngVerified","originalsVerified")), "fresh outcomes")
    need(a.line(base+"force-stop.txt")==f"external force-stop package={pkg} before={pids[1]} after=absent" and
         a.line(base+"host-resumed.txt")==f"resumed component={pkg}/com.greenezone.gzphotoeditor.MainActivity pid={pids[1]} seed={pids[0]}","live host stop")
    need(a.text(base+"status.txt")=="ordinary=0\nseed=0\nexternal-live-stop=0\nreopen=0\n","completed phase statuses")
    result.update(chain=chain,seed_proof=seed,reopen_proof=fresh)
    return result


def durable(a,prefix):
    zero(a,prefix+"guest-terminal.txt")
    zero(a,prefix+"guest-dispatch.exit-code.txt")
    need(a.text(prefix+"guest-capture-status.txt")=="stdout_adb=0\nstdout_tee=0\nstderr_adb=0\nterminal_zero=0\n","durable capture: "+prefix)

def check_emitter(a,completed,observation):
    base="pro-context/" if completed else "pro-publication/"
    name="reopen" if completed else "publish-reopen"
    pre=base+name+"/"
    seed_path=base+("seed/success-log.txt" if completed else "publish-seed/held-log.txt")
    old=[line for line in a.text(seed_path).splitlines() if line.startswith(("seed proof=",) if completed else
                                                                           ("publish-held-chunk=","publish-held proof="))]
    pid=observation["chain"]["seedPid"] if completed else observation["pids"]["held_and_stopped"]
    fresh=observation["chain"]["reopenPid"] if completed else observation["pids"]["fresh"]
    marker=a.line(pre+"boundary.txt")
    need(re.fullmatch("gz3-"+name+"-[0-9a-f]{32}",marker),"boundary nonce")
    em=a.doc(pre+"emitter.json")
    need(em["phase"]==name and em["seedPid"]==pid and em["freshPid"]==fresh and em["matchedStartProofFinish"] is True
         and em["boundary"]==marker and em["rootId"]==(observation["chain"]["rootId"] if completed else observation["root_id"]),
         "emitter evidence differs")
    raw=[l for l in a.text(pre+"success-log.full.txt").splitlines() if l and not l.startswith("--------- ")]
    one=a.line(pre+"success-log.txt")
    need(one.startswith(name+" proof=") and raw[-1]==one and raw[-2].rstrip()==marker,"fresh record and boundary")
    body=pub.parse(one.split("=",1)[1],"independent fresh payload")
    need(body==a.doc(pre+"pro-context-result.json") and body["reopenPid"]==fresh and body["seedPid"]==pid,
         "parsed payload does not match")
    need(len(raw)-2==em["verifiedEarlierRows"] and raw[:-2] in [[],old],"unknown residue")
    lines=a.read(pre+"logcat.txt").decode("utf-8","replace").splitlines()
    trace=[]
    for i,line in enumerate(lines):
        m=re.match(r"^\d\d-\d\d\s+\S+\s+(\d+)\s+\d+\s+(\w)\s+(GzProContext|TestRunner)\s*: (.*)$",line)
        if m:trace.append((i,int(m[1]),m[3],m[4]))
    tagged=[t for t in trace if t[2]=="GzProContext"]
    need([t[3] for t in tagged]==raw and all(t[1]==pid for t in tagged[:-2]) and tagged[-1][1]==fresh,"log emitters")
    start=tagged[-2][0]
    method="verifyProContext(com.greenezone.gzphotoeditor.ProContextRecoveryTest)"
    runner=[(i,p,msg) for i,p,tag,msg in trace if i>start and tag=="TestRunner" and
            msg in ("started: "+method,"finished: "+method)]
    need(len(runner)==2 and runner[0][0]<tagged[-1][0]<runner[1][0] and
         [r[1:] for r in runner]==[(fresh,"started: "+method),(fresh,"finished: "+method)],"wrong runner")
    return dict(receipt=em, rawSHA256=digest(a.read(pre+"success-log.full.txt")), timedSHA256=digest(a.read(pre+"logcat.txt")),
                boundaryLine=start+1,startLine=runner[0][0]+1,proofLine=tagged[-1][0]+1,finishLine=runner[1][0]+1)


def verify_cell(label,api,summary):
    a=archive(label)
    need(meta["jobs"][label]["conclusion"]=="success", label+" failed, keep partial observations separate")
    need(a.line("checkout.txt")==pub.CHECK and a.line("application-tree.txt")==pub.TREE,"tier stamps")
    need(a.line("api-level.txt")==str(api) and a.line("heap.txt")==("256m" if api==29 else "192m"),"tier heap")
    need(a.text("packages.txt").splitlines()==[pkg,pkg+".test",pkg+".test/androidx.test.runner.AndroidJUnitRunner"],"package IDs")
    need(hashes(a,("pilot-input/app.apk","pilot-input/test.apk"))==summary["pair"],"tier pair")
    absent=a.text("preinstall-package-absence.txt")
    for kind in ("app","test"):
        signature(a,kind,summary["apks"][kind])
        need(a.text(kind+"-install.txt")=="Performing Streamed Install\nSuccess\n",kind+" installation")
        need((pkg+(".test" if kind=="test" else "")+": absent\n") in absent,kind+" fresh install")
    rawlog=log(label)
    need("SHA256 digest of downloaded artifact is "+summary["archive"] in rawlog,"input linkage")
    if api==29:
        need("heap=256m" in a.text("guest-setup.txt") and "growth=256m" in a.text("guest-setup.txt"),"constrained runtime")
    completed=label.startswith("context")
    if completed:
        observation=verify_ordinary(a,api)
        casefiles={"RAW.txt":"ordinary.instrumentation.txt","JUNIT.xml":"ordinary/TEST-android-shard.xml",
                   "SEED.txt":"pro-context/seed/instrumentation.txt","REOPEN.txt":"pro-context/reopen/instrumentation.txt"}
    else:
        observation,packages=pub.tier(a,api,summary["pair"],[summary["apks"]["app"]["certificate_sha256"]])
        casefiles={"RAW.txt":pub.SEED+"before-stop-instrumentation.txt","JUNIT.xml":pub.FRESH+"junit/TEST-pro-context.xml",
                   "SEED.txt":pub.SEED+"instrumentation.txt","REOPEN.txt":pub.FRESH+"instrumentation.txt"}
    observation["emitterAudit"]=check_emitter(a,completed,observation)
    result={"api":api,"app":pub.APP,"check":pub.CHECK,"run":run["id"],"attempt":1,"signed_sha256":summary["pair"],
            "archive":a.sha256,"heap":a.line("heap.txt"),"files":{},"verified":observation}
    for dest,src in casefiles.items():
        b=a.read(src)
        (root/label/dest).write_bytes(b)
        result["files"][src]=digest(b)
    phase_data={}
    for p in sorted(a.relative_names()):
        if p.endswith((".txt",".xml",".json")) and (p.endswith(("-code.txt","terminal.txt","capture-status.txt","proof.txt","status.txt",
             "result.json","pid-chain.txt","invocation.txt","-utc.txt","/TEST-pro-context.xml","/aborted-proof.json"))):
            phase_data[p]=a.text(p)
    base="pro-context/" if completed else "pro-publication/"
    phase=base+("reopen/" if completed else "publish-reopen/")
    for p in ("emitter.json","boundary.txt","success-log.full.txt","success-log.txt","pro-context-result.json"):
        phase_data[phase+p]=a.text(phase+p)
    timing=a.read(phase+"logcat.txt").decode("utf-8","replace").splitlines()
    phase_data[phase+"logcat.txt selected lines"]={str(i):line for i,line in enumerate(timing,1)
        if " GzProContext:" in line or (" TestRunner:" in line and "verifyProContext(" in line)}
    if completed:
        for p in ("seed/pro-context-receipt.json","seed/success-log.txt","host-resumed.txt","force-stop.txt"):
            phase_data[base+p]=a.text(base+p)
    else:
        for p in ("chronology.json","publish-seed/held-proof.raw.json","publish-seed/held-log.txt",
                  "publish-seed/host-resumed.txt","force-stop.txt"):
            phase_data[base+p]=a.text(base+p)
    save(label+"/PHASES.json",phase_data)
    save(label+"/RECEIPT.json",result)
    print(label, "verified", a.sha256)
    a.close()

if __name__=="__main__":
    import sys
    if "input" in sys.argv or len(sys.argv)==1:
        data=inputs()
        print("Verified actual signed pair",data["pair"])
    else:
        data=json.loads((root/"INPUTS.json").read_text())
        need(data["check"]==pub.CHECK and data["run"]==run["id"],"input receipt run")
    for label in ("context29","context35","publish29"):
        if len(sys.argv)==1 or label in sys.argv:
            verify_cell(label,int(label[-2:]),data)
