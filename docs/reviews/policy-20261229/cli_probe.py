"""Exercise the proposal's parser, brief and wait limit with a synthetic clock in an isolated process."""
import sys,json,os,contextlib,io,argparse,ast,types,tempfile,re,tomllib
from datetime import datetime,timedelta,timezone
from pathlib import Path
G=Path(__file__).resolve().parent
import hashlib
if len(sys.argv)!=2:
    raise SystemExit('Supply the private, preverified, staged reader path. No live environment is used.')
candidate=Path(sys.argv[1])
if hashlib.sha256(candidate.read_bytes()).hexdigest()!='d2862438c7a520463b88dddcca49b3062c6ac22bde92359e43896cd1e2c14d02':
    raise SystemExit('Reader mismatch')

sys.path.insert(0,str(G))
import recheck as demo, audit as carried_audit, decisions as verified_receipts
from types import SimpleNamespace as Stub

class Fixed(datetime):
    stamp=demo.t('18:15:44.787')
    @classmethod
    def now(cls,tz):
        return cls.stamp
    @classmethod
    def advance(cls,duration):
        assert 0 < duration <= .004
        cls.stamp+=timedelta(seconds=duration)

def empty(*args,**kwargs):return {}
def config(*args):return dict(status='ACTIVE',rrule='synthetic')
def roster(*args,roster,**kwargs):return {k:dict(state='in_turn') for k in roster}
sys.modules['worker_handoffs']=Stub(WORKERS={},added_team_start=empty,returned_teams=empty,snapshot=roster)
sys.modules['team_readiness']=Stub(active_slots=empty,worker_routes=empty,capacity=empty,due_reviews=empty)
def contact(*args,**kwargs):return dict(action='KEEP_WATCH',contact_deadline_utc=demo.iso('18:20:00'))
src=candidate.read_text(encoding='utf-8')
names=set('main report_watch fresh_returns attention utc verified_teams team_options current_period checked_period read_cursor unique_fields'.split())
with tempfile.TemporaryDirectory() as sandbox:
 root=Path(sandbox)
 base=root/'sessions'/'a'/'b'/'c'
 base.mkdir(parents=True)
 (base/'rollout-0-fake.jsonl').touch()
 p=root/'snapshot.json'
 c=root/'state.json'
 q=dict(resume=demo.iso('18:00:00'),audit_anchor=demo.iso('18:00:00'),audit_pauses=[],teams='main')
 c.write_text(json.dumps(q))
 packet=demo.snapshot(json.loads((G/'receipts.json').read_bytes()))
 key=packet['intake']['reader']['binding']
 packet['actions']=[dict(binding=key,verified=True,minute=n,when=demo.iso(f'18:{n:02}:44.790')) for n in (5,10)]
 p.write_text(json.dumps(packet))
 env=dict(globals(),__doc__='Isolated test',__file__=str(root/'candidate.py'),TIMER='fake',ASTRA='fake',
    CURRENT_LEADS={'main':'fake'},TIGHTER_REPORTING=demo.t('00:00:00'),ROLE_CHANGE=demo.t('00:00:00'),
    os=Stub(environ={'CODEX_HOME':str(root)}),AUDIT_NOTICE=timedelta(seconds=150),AUDIT_INTERVAL=timedelta(hours=1),
    InboxWatch=lambda:Stub(pending={},observe=empty),inbox_boundary=empty,SOL='fake',
    time=Stub(sleep=Fixed.advance),datetime=Fixed,cursor_path=lambda:c,read_timer=config,contact_status=contact,
    observed_wake=empty,policy_drift=empty,temporary_engineering=empty,next_heartbeat=lambda a,b:b+timedelta(minutes=10))
 for node in ast.parse(src).body:
    if isinstance(node,ast.FunctionDef) and node.name in names:
        exec(ast.get_source_segment(src,node),env)
 def call(*args):
    sys.argv=['offline','--brief','--management-record',str(p),*args]
    out=io.StringIO()
    with contextlib.redirect_stdout(out):
        env['main']()
    return json.loads(out.getvalue())
 first=call()
 assert first['attention']['management_count']==0 and carried_audit.utc(first['next_management_utc'])==demo.t('18:15:44.790')
 wait=call('--wait')
 assert Fixed.stamp==demo.t('18:15:44.790') and wait['management_due']==[key+'/15'] and wait['attention']['management_count']==1
 p.write_text('{')
 Fixed.stamp=demo.t('19:00:00')
 bad=call('--wait')
 assert bad['event']=='HOURLY_AUDIT_DUE' and bad['management_incomplete'] and bad['management_due']
 assert json.loads(c.read_bytes())==q
 print('Synthetic CLI brief, 3ms simulated advance, exact maturity and simultaneous audit / unreadable claim passed')
