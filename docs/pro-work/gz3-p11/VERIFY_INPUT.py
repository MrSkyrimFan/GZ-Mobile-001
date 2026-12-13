
import urllib.request, hashlib, json, zipfile
from pathlib import Path

def verify_input_artifact(spec):
    folder=Path(spec["folder"]);folder.mkdir(parents=True,exist_ok=True)
    archive=folder/"inputs.zip"
    with urllib.request.urlopen(spec["url"],timeout=180) as response, archive.open("wb") as target:
        while True:
            chunk=response.read(1024*1024)
            if not chunk: break
            target.write(chunk)
    data_sha=hashlib.file_digest(archive.open("rb"),"sha256").hexdigest()
    assert archive.stat().st_size==spec["size"], (archive.stat().st_size,spec["size"])
    assert data_sha==spec["digest"].removeprefix("sha256:"),data_sha
    expected={"app.apk","test.apk","app-signature.txt","test-signature.txt","apks.sha256","pilot-checkout.txt","application-tree.txt","precheck-methods.csv"}
    with zipfile.ZipFile(archive) as z:
        assert set(z.namelist())==expected and len(z.namelist())==len(expected),z.namelist()
        assert z.testzip() is None
        for name in sorted(expected): (folder/name).write_bytes(z.read(name))
    assert (folder/"pilot-checkout.txt").read_text().strip()==spec["check"]
    assert (folder/"application-tree.txt").read_text().strip()==spec["tree"]
    selected=(folder/"precheck-methods.csv").read_text().strip().split(",")
    assert selected==spec["selectors"],selected
    rows=[line.split() for line in (folder/"apks.sha256").read_text().splitlines()]
    assert len(rows)==2 and {r[1].lstrip("*") for r in rows}=={"app.apk","test.apk"}
    expected_hashes={name.lstrip("*"):h for h,name in rows}
    reports=[]
    for name,receipt in (("app.apk","app-signature.txt"),("test.apk","test-signature.txt")):
        info=verify_apk(folder/name,folder/receipt)
        assert info["sha256"]==expected_hashes[name]
        info["archived_apksigner_receipt"]=receipt
        reports.append(info)
    assert reports[0]["package"]=="com.greenezone.gzphotoeditor.phonetest.v29"
    assert reports[1]["package"]==reports[0]["package"]+".test"
    result={"artifact_id":spec["artifact_id"],"archive_bytes":archive.stat().st_size,"archive_sha256":data_sha,"archive_digest_matched":True,"crc_verified":True,"entries":sorted(expected),"check":spec["check"],"application_commit":spec["app"],"application_tree":spec["tree"],"selectors":selected,"apks":reports}
    (folder/"verified-inputs.json").write_text(json.dumps(result,indent=2)+"\n")
    print(json.dumps(result))
    return result
