"""Offline recovery of already-terminal P11 run 49376195499 attempt 1.
Reads only previously acquired inputs. No network, CI, application or test execution.
APK cryptography reuses the separately verified, hash-bound APK_PROOF.json.
"""
from pathlib import Path
import hashlib
import json
import re
import sys
import zipfile
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parent
RUN = 49376195499
APP = "9a7dfc44afb38d64de5bc206757e2a69df7d8438"
TREE = "b15a3d66aeac9c0d800bbd1a9c9cd18786194945"
CHECK = "fe8e73241ae2fb684c182263455b383ea7a8b4b8"
CHECK_TREE = "04b2815195b8908d6b775e0ec9faa7bf7266be6c"
PACKAGE = "com.greenezone.gzphotoeditor.phonetest.v29"
CERT = "1cc98b2bb5695adeba8787f62bf5b7c1a41827e3140e9bfee4df6765dc22144a"
SPKI = "e84c02c972feb2f9ed9ddacad73c5d1bac6e2d5c47b3cbcbe2e7f3ffcf0c279e"
ARTIFACTS = {29: 16803525884, 35: 16803176009, "input": 16802577210}

def need(condition, message):
    if not condition:
        raise ValueError(message)

def read_json(name):
    return json.loads((ROOT / name).read_text())

def sha(data):
    return hashlib.sha256(data).hexdigest()

def file_record(path):
    data = path.read_bytes()
    return {"bytes": len(data), "sha256": sha(data)}

def save(name, value):
    (ROOT / name).write_text(json.dumps(value, indent=2) + "\n")

def leaf_map(tree):
    need(tree["truncated"] is False, "Truncated Git tree")
    leaves = [x for x in tree["tree"] if x["type"] != "tree"]
    need(len({x["path"] for x in leaves}) == len(leaves), "Duplicate Git path")
    return {x["path"]: (x["sha"], x["mode"], x["type"]) for x in leaves}

def log_clean(name):
    return re.sub(r"\x1b\[[0-9;]*m", "", (ROOT / name).read_text())

def signature_receipt(text):
    need("Verified using v2 scheme (APK Signature Scheme v2): true\n" in text, "Missing v2 receipt")
    need("Number of signers: 1\n" in text, "Unexpected signer count in receipt")
    need(f"Signer #1 certificate SHA-256 digest: {CERT}\n" in text, "Receipt certificate mismatch")
    need(f"Signer #1 public key SHA-256 digest: {SPKI}\n" in text, "Receipt SPKI mismatch")

meta = read_json("CI_METADATA.json")
pre = read_json("PREFLIGHT.json")
git = read_json("GIT_BINDING.json")
apk = read_json("APK_PROOF.json")
run = meta["run"]
need((run["id"], run["run_attempt"], run["event"], run["head_sha"], run["head_branch"]) ==
     (RUN, 1, "push", CHECK, "gpt/gz3-check-copyright"), "Run identity mismatch")
need((run["status"], run["conclusion"], run["head_commit"]["tree_id"]) ==
     ("completed", "success", CHECK_TREE), "Run status/tree mismatch")
jobs = meta["jobs"]["jobs"]
need(meta["jobs"]["total_count"] == len(jobs) == 3, "Unexpected job set")
need({x["id"] for x in jobs} == {151962109240, 151966584145, 151966584767}, "Job identity mismatch")
for j in jobs:
    need((j["run_id"], j["run_attempt"], j["head_sha"], j["status"], j["conclusion"]) ==
         (RUN, 1, CHECK, "completed", "success"), "Job binding/status mismatch")
    need(all(s["status"] == "completed" and s["conclusion"] == "success" for s in j["steps"]),
         "Unsuccessful job step")
need(git["app_commit"]["sha"] == APP and git["app_commit"]["tree"]["sha"] == TREE, "App commit/tree")
need([x["sha"] for x in git["app_commit"]["parents"]] ==
     ["6f8ac3597230901ceead4cf4c16532de85a897cf"], "App parent")
need(git["check_commit"]["sha"] == CHECK and git["check_commit"]["tree"]["sha"] == CHECK_TREE, "Check commit/tree")
need([x["sha"] for x in git["check_commit"]["parents"]] == [APP], "Check parent")
base, app, check = (leaf_map(git[k]) for k in ("base", "app", "check"))
changed_app = {p for p in set(base) | set(app) if base.get(p) != app.get(p)}
expected_app = {x["path"]: (x["sha"], x["mode"], x["type"]) for x in pre["application"]["manifest"]}
need(changed_app == set(expected_app), "Application manifest changed-path mismatch")
need(all(app.get(p) == identity for p, identity in expected_app.items()), "Application leaf mismatch")
need(len(app) == 1103 and len(changed_app) == 22 and len(set(base) - changed_app) == 1081, "App count")
changed_check = {p for p in set(app) | set(check) if app.get(p) != check.get(p)}
requested = {x["path"]: (x["sha"], x["mode"], x["type"]) for x in pre["check"]["scripts"]}
requested[".github/workflows/android-sharded-pilot.yml"] = (pre["check"]["workflowBlob"], "100644", "blob")
need(all(check.get(p) == identity for p, identity in requested.items()), "Runner overlay identity")
need(changed_check == {p for p in requested if app.get(p) != requested[p]}, "Unexpected check source change")
need(len(changed_check) == 6, "Expected six net changes from seven requested overlays")
need(all(app[p] == check[p] for p in app if p not in requested), "Non-runner input changed")

archives = {}
for a in meta["artifacts"]["artifacts"]:
    path = ROOT / (str(a["id"]) + ".zip")
    data = path.read_bytes()
    need(len(data) == a["size_in_bytes"] and "sha256:" + sha(data) == a["digest"], "Archive metadata mismatch")
    need(a["workflow_run"]["id"] == RUN and a["workflow_run"]["head_sha"] == CHECK and not a["expired"], "Archive run binding")
    with zipfile.ZipFile(path) as z:
        need(z.testzip() is None, "Archive CRC failure")
        entries = [{"name": i.filename, "bytes": i.file_size, "compressed": i.compress_size,
                    "crc": i.CRC, "sha256": sha(z.read(i))} for i in z.infolist()]
    log_name = "INPUT_LOG.txt" if a["id"] == ARTIFACTS["input"] else ("API29_LOG.txt" if a["id"] == ARTIFACTS[29] else "API35_LOG.txt")
    text = log_clean(log_name)
    need(f"SHA256 digest of uploaded artifact zip is {sha(data)}" in text, "Original upload digest mismatch")
    need(f"Artifact {a['name']} has been successfully uploaded! Final size is {len(data)} bytes. Artifact ID is {a['id']}" in text, "Original upload size/ID mismatch")
    archives[a["id"]] = {"artifact_id": a["id"], "name": a["name"], "bytes": len(data), "sha256": sha(data),
                         "crc_all": True, "original_upload_matches": True, "metadata_matches": True, "members": entries}
need(set(archives) == set(ARTIFACTS.values()), "Unexpected artifact set")
input_dir = ROOT / "input"
need((input_dir / "pilot-checkout.txt").read_text() == CHECK + "\n", "Input checkout")
need((input_dir / "application-tree.txt").read_text() == TREE + "\n", "Input tree")
expected_methods = pre["selectors"]
need(len(expected_methods) == len(set(expected_methods)) == 4, "Expected method count")
need((input_dir / "precheck-methods.csv").read_text() == ",".join(expected_methods) + "\n", "Input selector")
expected_hashes = []
for kind in ("app", "test"):
    p = apk[kind]
    actual = file_record(input_dir / (kind + ".apk"))
    need(p["verified"] is True and p["signer_count"] == 1, "APK proof not single-signer verified")
    need(actual == {"bytes": p["apk_size"], "sha256": p["apk_sha256"]}, "APK changed after verification")
    need(p["certificate_sha256"] == CERT and p["public_key_sha256"] == SPKI, "APK signer mismatch")
    need(all(x["certificate_spki_matches"] for x in p["signers"]), "Certificate SPKI mismatch")
    expected_manifest = {"package": PACKAGE + (".test" if kind == "test" else ""),
                         "version_code": 29 if kind == "app" else None,
                         "version_name": "0.12.17" if kind == "app" else None,
                         "min_sdk": 29, "target_sdk": 36}
    need(all(p["manifest"][k] == v for k, v in expected_manifest.items()), "Literal manifest mismatch")
    signature_receipt((input_dir / (kind + "-signature.txt")).read_text())
    expected_hashes.append(p["apk_sha256"])
need((input_dir / "apks.sha256").read_text().splitlines() ==
     [f"{h}  {kind}.apk" for h, kind in zip(expected_hashes, ("app", "test"))], "Input hash file")

raw_spec = re.findall(r"'([0-9a-f]{64})' '([^']+\.(?:cr2|arw))'(?: (\d+))?", (ROOT / "RAW_PREPARE.sh").read_text())
need(len(raw_spec) == 11 and len({x[1] for x in raw_spec}) == 11, "RAW canonical inventory")
raw_results = []
with zipfile.ZipFile(input_dir / "test.apk") as z:
    for digest, name, size in raw_spec:
        data = z.read("assets/raw_samples/" + name)
        need(sha(data) == digest and (not size or len(data) == int(size)), "Packaged RAW mismatch: " + name)
        raw_results.append({"name": name, "bytes": len(data), "sha256": sha(data)})

build = log_clean("INPUT_LOG.txt")
need("BUILD SUCCESSFUL in 5m 25s" in build and "72 actionable tasks: 72 executed" in build, "Build completion")
need("gradle --no-daemon --stacktrace :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest" in build, "Unfiltered JVM invocation")
for task in ("testDebugUnitTest", "assembleDebug", "assembleDebugAndroidTest"):
    need(re.search(r"> Task :app:" + task + r"\s*\n", build) is not None, "Missing completed task: " + task)
need("BUILD FAILED" not in build and "##[error]" not in build, "Build failure marker")
need(re.search(r"\[command\]/usr/bin/git log -1 --format=%H\n[^\n]*" + CHECK, build) is not None, "Original checkout log")
for name in [x[1] for x in raw_spec[:6]]:
    need(f"app/src/androidTest/assets/raw_samples/{name}: OK" in build, "Missing RAW provision verification: " + name)
temporary_verifications = re.findall(r"app/src/androidTest/assets/raw_samples/\.camera-original\.[A-Za-z0-9]+: OK", build)
need(len(temporary_verifications) == 5, "Expected five successful temporary-file RAW verifications")
need("raw-fixture-seed/test.apk: OK" in build, "Missing frozen seed verification")

tiers = {}
for api in (29, 35):
    d = ROOT / ("api" + str(api))
    read = lambda name: (d / name).read_text()
    need(read("checkout.txt") == CHECK + "\n" and read("application-tree.txt") == TREE + "\n", "Tier source binding")
    need(read("api-level.txt") == str(api) + "\n" and read("heap.txt") == ("256m\n" if api == 29 else "192m\n"), "Actual tier/heap")
    need(read("methods.csv") == ",".join(expected_methods) + "\n", "Tier selector")
    need(read("apks.sha256").splitlines() ==
         [f"{h}  pilot-input/{kind}.apk" for h, kind in zip(expected_hashes, ("app", "test"))], "Tier signed pair")
    for kind in ("app", "test"):
        signature_receipt(read(kind + "-signature.txt"))
        need(read(kind + "-install.txt") == "Performing Streamed Install\nSuccess\n", "Install failure")
    absent = read("preinstall-package-absence.txt")
    need(f"{PACKAGE}: absent\n" in absent and f"{PACKAGE}.test: absent\n" in absent, "Not fresh installations")
    need(read("packages.txt").splitlines() == [PACKAGE, PACKAGE + ".test", PACKAGE + ".test/androidx.test.runner.AndroidJUnitRunner"], "Runtime package binding")
    for name in ("ordinary.exit-code.txt", "ordinary.capture-exit-code.txt", "ordinary.guest-exit-proof.txt"):
        need(read(name) == "0\n", "Nonzero tier exit: " + name)
    need(read("runner-status.txt") == "ordinary=0\nrecovery=not-requested\n", "Unexpected runner phase")
    raw = read("ordinary.instrumentation.txt")
    events = []
    fields = {}
    for line in raw.splitlines():
        if line.startswith("INSTRUMENTATION_STATUS: "):
            key, _, value = line[len("INSTRUMENTATION_STATUS: "):].partition("=")
            fields[key] = value
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            need(all(k in fields for k in ("class", "test", "current", "numtests", "id")), "Incomplete raw identity")
            events.append({"identity": fields["class"] + "#" + fields["test"], "code": int(line.split(": ", 1)[1]),
                           "current": int(fields["current"]), "numtests": int(fields["numtests"]), "runner": fields["id"]})
            fields = {}
    need(len(events) == 8, "Unexpected raw event count")
    actual_order = []
    for i in range(4):
        start, end = events[2*i:2*i+2]
        need(start["code"] == 1 and end["code"] == 0 and start["identity"] == end["identity"], "Raw start/pass pairing")
        need(start["current"] == end["current"] == i+1 and start["numtests"] == end["numtests"] == 4, "Raw ordinal/count")
        need(start["runner"] == end["runner"] == "AndroidJUnitRunner", "Raw runner")
        actual_order.append(start["identity"])
    need(len(set(actual_order)) == 4 and set(actual_order) == set(expected_methods), "Raw method identities")
    need(raw.count("OK (4 tests)") == 1 and raw.count("INSTRUMENTATION_CODE: -1") == 1, "Raw terminal completion")
    xml = ET.fromstring(read("ordinary/TEST-android-shard.xml"))
    need(xml.tag == "testsuite" and all(xml.get(k) == str(v) for k, v in {"tests":4,"failures":0,"errors":0,"skipped":0}.items()), "JUnit totals")
    cases = xml.findall("testcase")
    observed = [x.get("classname") + "#" + x.get("name") for x in cases]
    need(observed == actual_order and len(cases) == 4 and not list(xml.iter("failure")) and not list(xml.iter("error")) and not list(xml.iter("skipped")), "JUnit identities/failures")
    durable = None
    if api == 35:
        need(raw.count("GZ_SHARD_INSTRUMENTATION_START") == 1 and raw.count("GZ_SHARD_INSTRUMENTATION_EXIT=0") == 1, "Durable raw witnesses")
        need(read("guest-terminal.txt") == read("guest-dispatch.exit-code.txt") == "0\n", "Durable exit/dispatch")
        capture = dict(x.split("=", 1) for x in read("guest-capture-status.txt").splitlines())
        need(capture == {"stdout_adb":"0","stdout_tee":"0","stderr_adb":"0","terminal_zero":"0"}, "Durable capture status")
        durable = {"starts":1,"exits":[0],"terminal":0,"dispatch":0,"capture":capture}
    else:
        need("heap=256m" in read("guest-setup.txt") and "growth=256m" in read("guest-setup.txt"), "API29 constrained heap setup")
    log = log_clean("API" + str(api) + "_LOG.txt")
    need("SHA256 digest of downloaded artifact is " + archives[ARTIFACTS["input"]]["sha256"] in log, "Tier input artifact linkage")
    need(re.search(r"\[command\]/usr/bin/git log -1 --format=%H\n[^\n]*" + CHECK, log) is not None, "Tier original checkout log")
    need("##[error]" not in log, "Tier error marker")
    record = {"status":"QUALIFIED_ON_ORIGINAL_INPUT","run":RUN,"attempt":1,"api":api,
              "heap":"256m" if api == 29 else "192m","application":APP,"application_tree":TREE,"check":CHECK,
              "artifact":archives[ARTIFACTS[api]],"same_signed_pair":expected_hashes,"certificate":CERT,"spki":SPKI,
              "fresh_install":True,"expected_selectors":expected_methods,"actual_method_order":actual_order,
              "raw_events":events,"junit":{"tests":4,"failures":0,"errors":0,"skipped":0,"identities":observed},
              "exits":{"ordinary":0,"capture":0,"guest":0},"durable":durable,
              "seconds":float(re.search(r"^Time: ([0-9.]+)$",raw,re.M).group(1)),
              "original_log":file_record(ROOT/("API"+str(api)+"_LOG.txt")),
              "raw":file_record(d/"ordinary.instrumentation.txt"),"junit_file":file_record(d/"ordinary/TEST-android-shard.xml"),
              "small_receipts":{p.relative_to(d).as_posix():p.read_text() for p in d.rglob("*") if p.is_file() and p.stat().st_size < 20000},
              "limits":["Four declared copyright/native146 methods only","No process-death recovery","No essential-record admission","No full P11 or owner/device clearance"]}
    tiers[api] = record
    save("API"+str(api)+".json",record)
    (ROOT/("API"+str(api)+"_RAW.txt")).write_bytes((d/"ordinary.instrumentation.txt").read_bytes())
    (ROOT/("API"+str(api)+"_JUNIT.xml")).write_bytes((d/"ordinary/TEST-android-shard.xml").read_bytes())

inputs = {"status":"SIGNED_INPUT_AND_TIERS_VERIFIED","run":RUN,"attempt":1,"application":APP,"tree":TREE,"check":CHECK,
          "archive":archives[ARTIFACTS["input"]],"app":apk["app"],"test":apk["test"],"raw_originals":raw_results,
          "canonical_raw_script_blob":"f96606bb747b970fca010abf83d2f8332cdfb3a7","selectors":expected_methods,
          "build":{"jvm":"unfiltered","apk_assemblies":"both","duration":"5m25s","tasks":72,"brand_and_permissions":"original successful step"},
          "source_verification":{"app_changed_paths":22,"app_unchanged_base_leaves":1081,"check_requested_overlays":7,"check_net_changes":6,
                                 "preflight":"482792b3a3b6bc7d8673d0eb5a93039ea08023f6"},
          "input_log":file_record(ROOT/"INPUT_LOG.txt"),
          "verifier":{"source_commit":"9669a4650c675da678f3c01107f2d0fc9a080b14","blob":"e6b5931dd881c9c60dbef93215eff533b4bfd689",
                      "record":file_record(ROOT/"VERIFY_APK.py")},
          "small_input_receipts":{p.name:p.read_text() for p in input_dir.iterdir() if p.is_file() and p.suffix != ".apk"},
          "request_clocks":{"first_successor_recovery":meta["request_clock"],"original_logs_and_archives":meta["completion_request"]}}
save("INPUTS.json",inputs)
save("ARCHIVES.json",list(archives.values()))
summary = {"run":RUN,"attempt":1,"input_verified":True,"tiers":{str(k):{"starts":4,"passes":4,"failures":0,"seconds":v["seconds"],"actual_method_order":v["actual_method_order"]} for k,v in tiers.items()},
           "app_sha256":apk["app"]["apk_sha256"],"test_sha256":apk["test"]["apk_sha256"],"certificate":CERT,"spki":SPKI,
           "source_review":"original preflight retained; exact trees rebound by successor","independent_recovery_review":"PENDING",
           "no_new_run":True,"watch":"CLOSED","last_remote_evidence_request":meta["completion_request"]}
save("SUMMARY.json",summary)
print(json.dumps(summary,indent=2))

