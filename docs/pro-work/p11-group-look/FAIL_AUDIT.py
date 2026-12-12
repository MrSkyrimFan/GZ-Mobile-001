#!/usr/bin/env python3
"""Preserve exact failed-run evidence and independently identify carryable passes.
This never converts a failed run into a passing receipt.
"""
import json, re, hashlib, sys
from pathlib import Path
from collections import Counter
import xml.etree.ElementTree as ET
from VERIFIER import Archive, require, hash_manifest, signature

folder=Path(sys.argv[1]); config=json.loads((folder/"CONFIG.json").read_text())
inputs=json.loads((folder/"INPUTS.json").read_text())
for key in ("run","application","applicationTree","check","selectors"):
    require(inputs[key]==config[key],"Input/config mismatch: "+key)
expected=config["selectors"]
failed="com.greenezone.gzphotoeditor.AndroidProEffectActionRouteTest#savedGroupAppearanceReplaysOrderedEffectsAndOpacityAcrossNamedGroups"
selector_bytes=(",".join(expected)+"\n").encode("ascii")
require(len(expected)==len(set(expected))==6,"Expected six exact methods")
require(len(selector_bytes)==747 and hashlib.sha256(selector_bytes).hexdigest()=="3968ef050c49922a41c4b7b62e34fc1e520dae47c89dff5d2c4f1ec4b71cd4b2","Scope byte identity")
results={}; archives={"inputs":inputs["archive"]}; packages_by_api=[]
for api in ("29","35"):
    arc=Archive(folder/("api"+api+".zip"),config["artifacts"]["api"+api])
    archives["api"+api]=arc.receipt
    for name,value in (("checkout.txt",config["check"]),("application-tree.txt",config["applicationTree"]),("api-level.txt",api),("heap.txt","256m" if api=="29" else "192m")):
        require(arc.text(name).strip()==value,"Identity differs: "+name)
    require(arc.zip.read("methods.csv")==selector_bytes,"Selector bytes differ")
    require(hash_manifest(arc.text("apks.sha256"))=={n:v["sha256"] for n,v in inputs["apks"].items()},"Input hashes differ")
    for name in ("app-signature.txt","test-signature.txt"):
        require(signature(arc.text(name))==inputs["singleMatchingV2Signer"],"Signer differs")
    packages=arc.text("packages.txt").strip().splitlines(); packages_by_api.append(packages)
    require(len(packages)==3,"Package count")
    app,test,runner=packages
    require(app.startswith("com.greenezone.gzphotoeditor.phonetest.v") and test==app+".test" and runner==test+"/androidx.test.runner.AndroidJUnitRunner","Package/runner identity")
    absence=arc.text("preinstall-package-absence.txt")
    for package in (app,test):
        require(package+": absent" in absence,"Preinstalled package")
    for name in ("app-install.txt","test-install.txt"):
        require(re.search(r"^Success\s*$",arc.text(name),re.M),"Installation failed")
    exits={name:arc.text(name).strip() for name in ("ordinary.exit-code.txt","ordinary.capture-exit-code.txt","ordinary.guest-exit-proof.txt")}
    require(set(exits.values())=={"0"},"Capture/launcher failed")
    require(arc.text("runner-status.txt")=="ordinary=1\nrecovery=not-requested\n","Failed runner receipt differs")
    raw=arc.text("ordinary.instrumentation.txt")
    if api=="29":
        dex=arc.text("pre-instrumentation-dex-verification.txt")
        for package in (app,test):
            require("Package verifier "+package+": Success" in dex,"DEX verification")
        require("guest-terminal.txt" not in arc.zip.namelist(),"Unexpected durable route")
    else:
        require(arc.text("guest-terminal.txt")=="0\n","Durable terminal")
        require(arc.text("guest-dispatch.exit-code.txt")=="0\n","Guest dispatch")
        require(re.findall(r"^GZ_SHARD_INSTRUMENTATION_START$",raw,re.M)==["GZ_SHARD_INSTRUMENTATION_START"],"Guest start marker")
        require(re.findall(r"^GZ_SHARD_INSTRUMENTATION_EXIT=.*$",raw,re.M)==["GZ_SHARD_INSTRUMENTATION_EXIT=0"],"Guest exit marker")
        require(re.findall(r"^selector SHA-256: ([0-9a-f]{64})$",arc.text("ordinary.selector-transfer.txt"),re.M)==[hashlib.sha256(selector_bytes).hexdigest()],"Transferred selector")
        guest=arc.zip.read("guest-instrumentation.sh")
        require(len(guest)==593 and hashlib.sha256(guest).hexdigest()=="2d3c8711938631ba38ec6fb0a9ec45662d28c0afa9341d9d603acc63ed067cd6","Frozen guest script")
        capture=dict(line.split("=",1) for line in arc.text("guest-capture-status.txt").splitlines())
        require(capture=={"stdout_adb":"0","stdout_tee":"0","stderr_adb":"0","terminal_zero":"0"},"Capture proof")
        require(runner in arc.text("launch-readiness.txt"),"Installed runner readiness")
    fields={}; starts=[]; statuses={}; active=set()
    for line in raw.splitlines():
        if line.startswith("INSTRUMENTATION_STATUS: "):
            key,sep,value=line[len("INSTRUMENTATION_STATUS: "):].partition("=")
            if sep: fields[key]=value
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            code=int(line.split(": ",1)[1])
            if "class" in fields or "test" in fields:
                require("class" in fields and "test" in fields,"Partial identity")
                identity=fields["class"]+"#"+fields["test"]
                require(int(fields.get("numtests","6"))==6 and code in (1,0,-2),"Unexpected raw status")
                if code==1:
                    require(identity not in starts,"Duplicate start")
                    starts.append(identity); active.add(identity)
                else:
                    require(identity in active and identity not in statuses,"Invalid completion")
                    active.remove(identity); statuses[identity]=code
            fields={}
    require(not active and Counter(starts)==Counter(expected) and set(statuses)==set(expected),"Incomplete/extra raw methods")
    require([name for name,code in statuses.items() if code==-2]==[failed],"Unexpected failed method set")
    require(re.findall(r"^INSTRUMENTATION_CODE: (-?\d+)\s*$",raw,re.M)==["-1"],"Runner terminal")
    require("FAILURES!!!" in raw and "Tests run: 6,  Failures: 1" in raw,"Failed summary missing")
    xml=ET.fromstring(arc.text("ordinary/TEST-android-shard.xml"))
    require({k:int(xml.attrib[k]) for k in ("tests","failures","errors","skipped")}=={"tests":6,"failures":1,"errors":1,"skipped":0},"JUnit suite counts differ")
    ids=[]; failures=[]
    for case in xml.iter("testcase"):
        identity=case.attrib["classname"]+"#"+case.attrib["name"];ids.append(identity)
        require(not any(x.tag in ("error","skipped") for x in case),"Unexpected case error/skip")
        fs=list(case.iter("failure"))
        require(len(fs)==(1 if statuses[identity]==-2 else 0),"Raw/JUnit status mismatch")
        for f in fs:
            require("Condition still not satisfied after 15000 ms" in (f.text or "") and "AndroidProEffectActionRouteTest.kt:2338" in (f.text or ""),"Failed boundary differs")
            failures.append({"id":identity,"message":f.attrib.get("message"),"stack":f.text})
    require(Counter(ids)==Counter(expected),"Exact JUnit identities")
    system=[x.text for x in xml.iter("system-err")]
    require(system==["Successful runner summary does not match completed tests: []"],"Unexpected converter error")
    seconds=re.findall(r"^Time:\s*([0-9.]+)\s*$",raw,re.M)
    results[api]={"total":6,"passed":5,"failed":1,"skipped":0,"seconds":float(seconds[-1]),"rawStatuses":statuses,"rawStartsAndCompletions":"EXACT","junit":{"tests":6,"failures":1,"errors":1,"skipped":0,"systemError":system[0]},"failure":failures[0],"sourceTreeSelectorsApksSigners":"EXACT","installation":"SUCCESS_ON_VERIFIED_FRESH_GUEST","exits":exits,"durableTerminal":"ZERO" if api=="35" else "NOT_APPLICABLE_INITIALIZED_GUEST_PROOF_NOT_INDEPENDENT","carryablePasses":[n for n,c in statuses.items() if c==0]}
require(packages_by_api[0]==packages_by_api[1],"Cross-tier packages differ")
out={"verdict":"FAILED_RUN_VERIFIED_PARTIAL_PASSES_ONLY","run":config["run"],"application":config["application"],"applicationTree":config["applicationTree"],"check":config["check"],"archives":archives,"apks":inputs["apks"],"signer":inputs["singleMatchingV2Signer"],"apis":results,"limits":"Host installed-input hashes and fresh installation verified; installed /data/app files not independently pulled/hashed. One failed application method and converter system-error remain in each original receipt."}
(folder/"FAIL_RECEIPTS.json").write_text(json.dumps(out,indent=2)+"\n")
print(json.dumps(out,indent=2))
