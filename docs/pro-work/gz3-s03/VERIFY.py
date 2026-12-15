"""Read one complete joint S03 input and the four original artifact ZIP files beside this script."""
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
    "com.greenezone.gzphotoeditor.ProContextRecoveryTest#verifyProContext",
    "com.greenezone.gzphotoeditor.ProContextRecoveryTest#invalidTargetsFallBackWithoutChangingNamedWork",
    "com.greenezone.gzphotoeditor.ProCloneRefreshUiTest#refreshesSavedCloneAfterDonorEditAndRecoversFromSourceRefusal",
    "com.greenezone.gzphotoeditor.ProRepairStrengthUiTest#selectedHealStrengthKeepsFrozenPixelsThroughRefusalAndRecovery",
    "com.greenezone.gzphotoeditor.ProRepairStrengthUiTest#cloneAndMatchPatchDecksEditSelectedFrozenDonorStrength",
    "com.greenezone.gzphotoeditor.AndroidU1ReviewProSaveTest#canceledInlineProSaveAcknowledgesOnlyItsCapturedRevisionAndReusesTheNamedTarget"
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

def durable(a,prefix):
    zero(a,prefix+"guest-terminal.txt")
    zero(a,prefix+"guest-dispatch.exit-code.txt")
    need(a.text(prefix+"guest-capture-status.txt")=="stdout_adb=0\nstdout_tee=0\nstderr_adb=0\nterminal_zero=0\n","durable capture: "+prefix)

def failed_context(a,api):
    need(a.text("methods.csv")==",".join(methods)+"\n","failed selector identity")
    for name in ("ordinary.exit-code.txt","ordinary.capture-exit-code.txt","ordinary.guest-exit-proof.txt"):
        zero(a,name)
    if api==35:
        durable(a,"")
    need(a.line("context-wrapper.exit-code.txt")=="1" and
         a.text("runner-status.txt")=="ordinary=1\nrecovery=not-requested\n","ordinary failure")
    need(not any(n.endswith("/instrumentation.txt") for n in a.relative_names()),"external phases were not expected")
    raw=a.text("ordinary.instrumentation.txt")
    ids=re.findall(r"^INSTRUMENTATION_STATUS: class=(.*)$",raw,re.M)
    tests=re.findall(r"^INSTRUMENTATION_STATUS: test=(.*)$",raw,re.M)
    codes=re.findall(r"^INSTRUMENTATION_STATUS_CODE: (-?\d+)$",raw,re.M)
    expected=[methods[i] for i in (0,1,2,4,3,5)]
    names=[c+"#"+t for c,t in zip(ids,tests)]
    need(len(ids)==len(tests)==len(codes)==12 and names==[m for m in expected for _ in range(2)] and
         codes==[v for m in expected for v in ("1","-2" if m in methods[3:5] else "0")],"partial raw pairs")
    xml=ET.fromstring(a.read("ordinary/TEST-android-shard.xml"))
    need([xml.get(k) for k in ("tests","failures","errors","skipped")]==["6","2","1","0"],"mixed totals")
    cases=list(xml.iter("testcase"))
    need([x.get("classname")+"#"+x.get("name") for x in cases]==expected and
         all([n.tag for n in x]==(["failure"] if m in methods[3:5] else []) for x,m in zip(cases,expected)),
         "exact failed JUnit methods")
    error=xml.findtext("system-err")
    need(error=="Successful runner summary does not match completed tests: []","summary mismatch")
    diffs=[]
    for method,stack in zip(expected[3:5],raw.split("INSTRUMENTATION_STATUS: stack=")[1:]):
        before,sep,actual=stack.splitlines()[0].partition("> but was:<")
        before=before.partition("expected:<")[-1]
        projected=before.split("settledContext=")[0]+"settledContext=null, settledContextDocument=null, checkpointBinding=null)>"
        need(sep and "tool=LAYERS" in before and projected.startswith(actual) and len(actual)>5000,"session mismatch")
        need((method==methods[3])==(actual==projected),"complete Heal, partial Clone capture")
        diffs.append(dict(method=method,actualChars=len(actual),expectedNullPairChars=len(projected),
                          exact=actual==projected,priorTool="LAYERS"))
    need(len(diffs)==2,"failure receipt count")
    return dict(raw=list(zip(names,codes)),passes=[m for m in expected if m not in methods[3:5]],
                failures=diffs,summaryError=error,wrapper=1,externalPhases="unreached")


def failed_publication(a):
    need(a.line("context-wrapper.exit-code.txt")=="1","expected failed wrapper")
    held,proof_sha=pub.held_proof(a,pkg)
    for path in (pub.SEED+"logcat-clear.exit-code.txt",pub.SEED+"guest-dispatch.exit-code.txt"):
        zero(a,path)
    for name in ("launcher.exit-code.txt","capture.exit-code.txt","guest-exit-proof.txt","junit-conversion.exit-code.txt","logcat-clear.exit-code.txt"):
        zero(a,pub.FRESH+name)
    pub.raw_method(a.text(pub.SEED+"before-stop-instrumentation.txt"),"publish-seed","before-stop")
    terminal=int(a.line(pub.SEED+"guest-terminal.txt"))
    reasons=pub.raw_method(a.text(pub.SEED+"instrumentation.txt"),"publish-seed","aborted",terminal)
    aborted=a.doc(pub.SEED+"aborted-proof.json")
    need(all(held[k]==aborted[k] for k in pub.IDENTITY) and aborted["starts"]==1 and aborted["testCompletions"]==0 and
         aborted["normalSuccess"] is False and aborted["actualLiveStopVerified"] is True and
         reasons==aborted["interruptionReasons"] and aborted["guestShellExit"]==terminal,"stopped seed")
    pub.raw_method(a.text(pub.FRESH+"instrumentation.txt"),"publish-reopen","fresh")
    pub.junit(a)
    old=[l for l in a.text(pub.SEED+"held-log.txt").splitlines() if l.startswith("publish-held")]
    tagged=[l for l in a.text(pub.FRESH+"success-log.txt").splitlines() if l.startswith("publish-")]
    need(len(old)==68 and old==tagged[:-1] and tagged[-1].startswith("publish-reopen proof="),"mixed proof log")
    fresh=pub.parse(tagged[-1].split("=",1)[1],"raw fresh")
    need(all(fresh[k]==held[k] for k in ("seedPid","rootId","ownerId","nativeOwnerId","workId","sourceRevision",
         "catalogRevisionA","catalogRevisionB","targetId","hostComponent")) and fresh["heldProofSha"]==proof_sha and
         all(fresh[k] is True for k in pub.FLAGS) and fresh["reopenPid"]!=held["seedPid"], "fresh identity")
    timed=a.text(pub.FRESH+"logcat.txt")
    rows=re.findall(r"^\d\d-\d\d\s+\S+\s+(\d+)\s+\d+\s+I\s+GzProContext: (.*)$",timed,re.M)
    need(rows==[(str(held["seedPid"]),m) for m in old]+[(str(fresh["reopenPid"]),tagged[-1])],"prior/fresh emitters")
    need(a.line(pub.ROOT+"force-stop.txt")==f"external force-stop package={pkg} before={held['seedPid']} after=absent","live stop")
    stamps=[int(a.line(pub.ROOT+k+".ns.txt")) for k in pub.EVENTS]
    need(all(x<y for x,y in zip(stamps,stamps[1:])),"stop chronology")
    need("Fresh recovery must emit exactly one independent proof after ordinary completion." in log("publish29"),
         "first failed gate")
    return dict(wrapper=1,interruption=aborted,priorRows=len(old),rawFresh=fresh,orderedNs=stamps,
                boundary="post-reopen mixed log rejection, no successful aggregate",freshRawAndJUnit=1)


def verify_cell(label,api,summary):
    a=archive(label)
    verdict=meta["jobs"][label]["conclusion"]
    need(verdict==("success" if label=="publish35" else "failure"),"preserve mixed results")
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
        observation=failed_context(a,api)
        casefiles={"RAW.txt":"ordinary.instrumentation.txt","JUNIT.xml":"ordinary/TEST-android-shard.xml"}
    else:
        if api==29:
            observation=failed_publication(a)
        else:
            observation,packages=pub.tier(a,api,summary["pair"],[summary["apks"]["app"]["certificate_sha256"]])
        casefiles={"RAW.txt":pub.SEED+"before-stop-instrumentation.txt","JUNIT.xml":pub.FRESH+"junit/TEST-pro-context.xml",
                   "SEED.txt":pub.SEED+"instrumentation.txt","REOPEN.txt":pub.FRESH+"instrumentation.txt"}
    result={"api":api,"app":pub.APP,"check":pub.CHECK,"run":run["id"],"attempt":1,"signed_sha256":summary["pair"],
            "archive":a.sha256,"heap":a.line("heap.txt"),"files":{},"jobResult":verdict,"evidence":observation}
    for dest,src in casefiles.items():
        b=a.read(src)
        (root/label/dest).write_bytes(b)
        result["files"][src]=digest(b)
    phase_data={}
    for p in sorted(a.relative_names()):
        if p.endswith((".txt",".xml",".json")) and (p.endswith(("-code.txt","terminal.txt","capture-status.txt","proof.txt","status.txt",
             "result.json","pid-chain.txt","invocation.txt","-utc.txt","/TEST-pro-context.xml","/aborted-proof.json"))):
            phase_data[p]=a.text(p)
    save(label+"/PHASES.json",phase_data)
    save(label+"/RECEIPT.json",result)
    print(label, "observed",verdict, a.sha256)
    a.close()

if __name__=="__main__":
    import sys
    if "input" in sys.argv or len(sys.argv)==1:
        data=inputs()
        print("Verified actual signed pair",data["pair"])
    else:
        data=json.loads((root/"INPUTS.json").read_text())
        need(data["check"]==pub.CHECK and data["run"]==run["id"],"input receipt run")
    for label in ("context29","context35","publish29","publish35"):
        if len(sys.argv)==1 or label in sys.argv:
            verify_cell(label,int(label[-2:]),data)
