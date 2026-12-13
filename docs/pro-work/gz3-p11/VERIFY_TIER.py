
import json,hashlib,re,zipfile,xml.etree.ElementTree as ET
from pathlib import Path

def verify_tier(spec):
    root=Path(spec["folder"]); archive=root/"receipts.zip"
    digest=hashlib.file_digest(archive.open("rb"),"sha256").hexdigest()
    assert archive.stat().st_size==spec["size"]
    assert digest==spec["digest"].removeprefix("sha256:")
    with zipfile.ZipFile(archive) as z:
        assert z.testzip() is None
    inp=json.loads(Path(spec["input_proof"]).read_text())
    selected=(root/"methods.csv").read_text().strip().split(",")
    expected=spec["selectors"]
    assert selected==expected
    assert (root/"checkout.txt").read_text().strip()==inp["check"]==spec["check"]
    assert (root/"application-tree.txt").read_text().strip()==inp["application_tree"]==spec["tree"]
    assert (root/"api-level.txt").read_text().strip()==str(spec["api"])
    assert (root/"heap.txt").read_text().strip()==("256m" if spec["api"]==29 else "192m")
    sha_rows=[l.split() for l in (root/"apks.sha256").read_text().splitlines()]
    assert len(sha_rows)==2
    assert {n.lstrip("*"):h for h,n in sha_rows}=={"pilot-input/"+a["file"]:a["sha256"] for a in inp["apks"]}
    packages=(root/"packages.txt").read_text().splitlines()
    assert packages==[inp["apks"][0]["package"],inp["apks"][1]["package"],inp["apks"][1]["package"]+"/androidx.test.runner.AndroidJUnitRunner"]
    absence=(root/"preinstall-package-absence.txt").read_text()
    for a in inp["apks"]:
        assert a["package"]+": absent" in absence
    for a,receipt in zip(inp["apks"],("app-signature.txt","test-signature.txt")):
        s=(root/receipt).read_text()
        assert "Verifies" in s and "Verified using v2 scheme (APK Signature Scheme v2): true" in s
        for i,signer in enumerate(a["v2_signers"],1):
            for label,key in (("certificate","certificate_sha256"),("public key","public_key_sha256")):
                m=re.search(r"Signer #"+str(i)+" "+label+r" SHA-256 digest:\s*([0-9a-fA-F:]+)",s)
                assert m and m.group(1).replace(":","").lower()==signer[key]
    checks={}
    for n in ("app-install.txt","test-install.txt"):
        value=(root/n).read_text();checks[n]="Success" in value and "Failure" not in value
    exit_names=["ordinary.exit-code.txt","ordinary.capture-exit-code.txt","ordinary.guest-exit-proof.txt"]
    if spec["api"]==35: exit_names+=["guest-terminal.txt","guest-dispatch.exit-code.txt"]
    exits={n:(root/n).read_text().strip() for n in exit_names}
    checks["required_exits"]=all(v=="0" for v in exits.values())
    if spec["api"]==35:
        captures=dict(l.split("=",1) for l in (root/"guest-capture-status.txt").read_text().splitlines())
        checks["durable_capture"]=bool(captures) and all(v=="0" for v in captures.values())
    raw=(root/"ordinary.instrumentation.txt").read_text()
    status={};events=[];terminal=[]
    for l in raw.splitlines():
        if l.startswith("INSTRUMENTATION_STATUS: "):
            item=l[len("INSTRUMENTATION_STATUS: "):]
            if "=" in item:
                k,v=item.split("=",1);status[k]=v
        elif l.startswith("INSTRUMENTATION_STATUS_CODE: "):
            code=int(l.split(": ",1)[1])
            events.append({"method":status.get("class","")+"#"+status.get("test",""),"code":code,"status":dict(status)})
            status={}
        elif l.startswith("INSTRUMENTATION_CODE: "):
            terminal.append(int(l.split(": ",1)[1]))
    starts=[e["method"] for e in events if e["code"]==1]
    completed=[e["method"] for e in events if e["code"]==0]
    failed=[e for e in events if e["code"] not in (0,1)]
    checks["raw_starts"]=len(starts)==len(expected) and set(starts)==set(expected)
    checks["raw_completions"]=len(completed)==len(expected) and set(completed)==set(expected)
    checks["raw_no_failure_skip"]=not failed
    checks["raw_terminal"]=terminal==[-1]
    marker_count=1 if spec["api"]==35 else 0
    checks["guest_markers"]=raw.count("GZ_SHARD_INSTRUMENTATION_START")==marker_count and raw.count("GZ_SHARD_INSTRUMENTATION_EXIT=0")==marker_count
    suite=ET.parse(root/"ordinary/TEST-android-shard.xml").getroot()
    cases=[{"method":n.attrib.get("classname","")+"#"+n.attrib.get("name",""),"failure":[x.text or "" for x in n.findall("failure")],"error":[x.text or "" for x in n.findall("error")],"skipped":len(n.findall("skipped"))} for n in suite.iter("testcase")]
    junit_counts={k:int(suite.attrib.get(k,0)) for k in ("tests","failures","errors","skipped")}
    checks["junit_counts"]=junit_counts=={"tests":len(expected),"failures":0,"errors":0,"skipped":0}
    checks["junit_methods"]=len(cases)==len(expected) and {c["method"] for c in cases}==set(expected)
    checks["junit_no_failure_skip"]=all(not c["failure"] and not c["error"] and not c["skipped"] for c in cases)
    checks["runner_status"]=(root/"runner-status.txt").read_text().splitlines()==["ordinary=0","recovery=not-requested"]
    result={"artifact_id":spec["artifact_id"],"archive_bytes":archive.stat().st_size,"archive_sha256":digest,"crc_verified":True,"api":spec["api"],"heap":(root/"heap.txt").read_text().strip(),"check":spec["check"],"application_tree":spec["tree"],"input_artifact_id":inp["artifact_id"],"apks":{a["file"]:a["sha256"] for a in inp["apks"]},"package":packages[0],"selectors":selected,"raw_starts":starts,"raw_passes":completed,"raw_failures":failed,"raw_terminal_codes":terminal,"junit":junit_counts,"junit_cases":cases,"exits":exits,"checks":checks,"passed":all(checks.values())}
    (root/"verified-tier.json").write_text(json.dumps(result,indent=2)+"\n")
    print(json.dumps(result))
    assert result["passed"],"Tier has unqualified checks; original outcomes are preserved"
    return result
