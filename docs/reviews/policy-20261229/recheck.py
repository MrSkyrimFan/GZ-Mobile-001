"""Run offline with Python 3.11+ and -B. Use only the evidence supplied in this folder."""
from pathlib import Path
from datetime import timedelta as delta
import tempfile,json,random,itertools,sys
sys.path.insert(0,str(Path(__file__).resolve().parent))
import audit as a
from decisions import reconcile, binding, identity, text_id, fingerprint, clock_brief, hold_id, release_id
from lifecycle import Slot,consume

def check(test, label):
    if not test:
        raise AssertionError(label)

def iso(t):
    return '2026-12-29T'+t+'Z'

def t(s):
    return a.utc(iso(s))

def timer_checks():
    cutoff=iso('20:12:02.420')
    r=a.baseline(dict(teams='main',resume=iso('20:57:38.261'),hourly_started=cutoff,hourly_completed=cutoff))
    end=t('21:37:28.516')
    due,pending,pauses=a.period(r,end)
    check(not pending and due==t('20:36:33.480'),'H32')
    check(a.active(due,end,pauses)==delta(seconds=2979.598),'late')
    check(a.active(a.utc(cutoff),end,pauses)==delta(seconds=4450.658),'unreviewed')
    h17=iso('05:34:00.091')
    early=dict(r,resume=pauses[0][1].isoformat(),audit_pauses=r['audit_pauses'][:1],
               hourly_started=h17,hourly_completed=h17)
    check(a.period(early,end)[0]==t('06:36:33.480'),'H18')
    check(a.active(a.utc(h17),t('07:12:05.155'),pauses)==delta(seconds=5721.36),'H18 span')
    sim=a.resume_copy(r,end.isoformat(),iso('22:00:00'),t('22:00:00'))
    st=iso('22:00:00.001')
    sim=a.dispatch(sim,st,t('22:01:00'))
    check(a.period(sim,t('22:10:30'))[1],'audit pending')
    sim=a.complete(json.loads(json.dumps(sim)),st,t('22:10:30'))
    check(a.period(sim,t('22:10:30'))[:2]==(t('22:10:20.402'),False),'second due')
    rng=random.Random(524)
    for _ in range(300):
        origin=t('00:00:00')
        stop=rng.randrange(4100,16900)
        bounds=sorted(rng.sample(range(1,stop-1),4))
        spans=[(bounds[0],bounds[1]),(bounds[2],bounds[3])]
        adjust=lambda n:origin+delta(seconds=n)
        # Independent one-second reference including equality at a stop.
        hits=[]
        seconds=0
        for n in range(stop+3600):
            if any(x<=n<y for x,y in spans):
                continue
            seconds+=1
            if seconds%3600==0:
                hits.append(n+1)
        pattern=dict(audit_anchor=origin.isoformat(),resume=adjust(bounds[3]).isoformat(),
                     audit_pauses=[[adjust(x).isoformat(),adjust(y).isoformat()] for x,y in spans])
        possible=[n for n in range(hits[0],stop+1) if not any(x<=n<y for x,y in spans)]
        last=0
        if possible and rng.randrange(2):
            last=rng.choice(possible)
            pattern.update(hourly_started=adjust(last).isoformat(),hourly_completed=adjust(last).isoformat())
        check(a.period(pattern,adjust(stop))[0]==adjust(next(n for n in hits if n>last)),'per second')
    print('H18, H32, overdue, resume, intervening boundary and 300 second-by-second schedules passed')

def snapshot(rows):
    claim=dict(run='52578895959/1',occurrence=1,revision='82735e91',inputs=['dcb0608b','309bc600'],
               scope='GIF Split',owner='Main',recipient='Main',grant='8185815602',
               authority='qualification only',return_id=rows[0]['full_input_sha256'])
    intake={r['source']:dict(when=r['when'],full_input_sha256=r['full_input_sha256'],
            text_sha256=text_id(r['text']),binding=binding(dict(claim,decision='adoption')),
            type=k,claim=claim) for r,k in zip(rows,['result','accept','readback'])}
    return dict(messages=rows,prior=[],intake=intake,choices=[],actions=[],releases=[],progress=None)

def receipt_checks(rows):
    data=snapshot(rows)
    book=data['intake']
    now=t('18:16:00')
    def read(m=rows,p=(),at=now,choices=None,actions=(),releases=(),progress=None,pauses=()):
        return reconcile(m,p,book,at,choices=choices or {},actions=actions,releases=releases,
                         progress=progress,pauses=pauses)
    original=read(at=t('18:12:10.133'))
    key,e=next(iter(original['keep'].items()))
    check(len(original['keep'])==1 and not original['review'] and e['technical']=='scope only','recovered')
    check(original['alerts']=={(key,5),(key,10)} and original['next_due']==t('18:15:44.790'),'H29')
    progress=dict(result='synthetic prior checkpoint',when=iso('17:00:00'))
    for bad in [{},{'when':None},{'when':'invalid'},{'when':'2026-12-29T18:00:00'},{'when':iso('19:00:00')}]:
        for m in itertools.permutations([*rows,dict(bad,source='other',text='x')]):
            out=read(m,progress=progress)
            check(len(out['alerts'])==5 and len(out['review'])==1,'raw malformed time')
    for bad in [iso('19:00:00'),None]:
        check(len(read(progress=dict(progress,when=bad))['alerts'])==3,'progress isolation')
    acts=[dict(binding=key,verified=True,minute=x,when=iso(f'18:{x:02}:44.790')) for x in (5,10,15)]
    check(len(read(actions=[dict(acts[0],when=None)],progress=progress)['alerts'])==5,'action isolation')
    check(read(actions=acts[1:2])['alerts']=={(key,5),(key,15)},'ten only')
    partial=clock_brief(t('18:12:10.133'),dict(data,actions=acts[1:2]),[])
    check(partial['management_due']==[key+'/5'] and a.utc(partial['next_management_utc'])==t('18:15:44.790'),'brief')
    check(set(clock_brief(now,dict(data,actions=acts[1:2]),[])['management_due'])=={key+'/5',key+'/15'},'wait')
    check(not read(actions=acts)['alerts'],'prior handling')
    for field,new in dict(revision='next',inputs=['changed'],scope='B',recipient='other',grant='2',
                          authority='integration',owner='other',occurrence=2,return_id='new').items():
        changed=dict(e,**{field:new})
        v=read([], [changed],actions=acts)
        check(len(v['alerts'])==3 and v['issues'],field)
        if identity(changed)==identity(e):
            for p in ([e,changed],[changed,e]):
                out=read([],p,actions=acts)
                check(len(out['alerts'])==3 and out['review'],'conflicting revisions')
    earlier=dict(e,at=iso('17:59:00'))
    for p in ([earlier,e],[e,earlier]):
        v=read([],p,actions=acts)
        check(v['age'][key][1]==delta(minutes=17) and v['review'] and not v['alerts']
              and len([x for x in v['issues'] if 'late' in x])==3,'time correction')
    other=dict(e,run='second')
    del other['technical']
    out=read(p=[other])
    check('technical' not in out['keep'][binding(other)],'alias')
    for corrupt in [dict(rows[2],text=rows[2]['text']+' HOLD'),dict(rows[2],full_input_sha256='new')]:
        out=read([*rows[:2],corrupt],actions=acts)
        check(out['review'] and out['states'][key]=='reader reconciliation' and len(out['alerts'])==3,'reader')
    opt=dict(binding=key,verified=True,missing='separate grant',on='verified disposition',
             responsible='Main',at=iso('18:03:00'))
    def choose(x):return {identity(e):x}
    for option,label in [(dict(opt,on=''),'incomplete'),(dict(binding=key,verified=True),'withheld')]:
        out=read(choices=choose(option))
        check(out['states'][key]==label and key in out['keep'],label)
    available=dict(e,authority='integration')
    for uncertainty,proof,label in [(True,True,'retain custody'),(False,False,'proof needed'),(False,True,'separate gates only')]:
        claim=dict(available,uncertain=uncertainty)
        k=binding(claim)
        out=read([], [claim],choices=choose(dict(binding=k,verified=proof,permission=True)))
        check(out['states'][k]==label and k in out['keep'],label)
    check(read(choices=choose(opt))['states'][key]=='deferred','hold')
    rel=dict(binding=key,hold=hold_id(opt),when=iso('18:08:00'),verified=True,
             responsible='Main',on=opt['on'],proof='synthetic proof')
    check(read(choices=choose(opt),releases=[dict(rel,on='wrong')])['states'][key]=='reader reconciliation','release')
    reopened=fingerprint([key,'released',hold_id(opt),release_id(rel)])
    fresh=read(choices=choose(opt),releases=[rel],actions=acts)
    check(fresh['alerts']=={(reopened,5)} and fresh['next_due']==t('18:18:00'),'fresh interval')
    done=dict(binding=reopened,type='decision recorded',evidence='synthetic disposition',verified=True,
              uncertain=False,when=iso('18:11:00'))
    final=choose(opt)
    final['outcome',reopened]=done
    pack=dict(data,choices=[dict(id=list(k),value=v) for k,v in final.items()],prior=[other],releases=[rel])
    z=clock_brief(now,json.loads(json.dumps(pack)),[])
    check(z['management_keep']==[binding(other)] and len(z['management_due'])==3,'disposition')
    evening=[[iso('20:46:22.823'),iso('20:57:38.261')]]
    post=t('20:58:38.261')
    out=read([], [dict(e,at=iso('20:45:22.823'))],at=post,progress=dict(progress,when=iso('20:20:22.823')),pauses=evening)
    check(not out['alerts'] and out['age'][key]==(delta(seconds=795.438),delta(minutes=2))
          and out['next_due']==t('21:01:38.261'),'active time')
    print('Intake, 120 permutations, H29, partial handling, changed evidence, deferral, release, disposition and halt passed')

def main():
    timer_checks()
    raw=Path(__file__).with_name('receipts.json').read_bytes()
    check(__import__('hashlib').sha256(raw).hexdigest()=='581ef97608cee5a45f7930e205ec5181d663e8dab0a9bf6727808e356ac0abd6','fixture')
    rows=json.loads(raw)
    for r in rows:
        check(text_id(r['text'])==r['projection_sha256'],'projection')
    receipt_checks(rows)
    s=Slot()
    s.held.add('held')
    s.reserved=[('a','reader'),('b','other')]
    check(not s.begin('Main','a','reader') and not s.begin('Astra 1','held','reader')
          and not s.begin('Astra 1','b','other') and s.begin('Astra 1','a','reader')
          and not s.begin('Astra 1','b','other') and not s.end('Astra 1','a','other',True)
          and s.end('Astra 1','a','reader',True) and not s.begin('Astra 1','a','reader'),'custody')
    with tempfile.TemporaryDirectory() as d:
        ok=('historical stop','A','A76','previously admitted')
        check(not consume(d,*ok[:-1],'unrelated') and consume(d,*ok) and not consume(d,*ok),'single use')
    print('Isolated slot and once-only finish controls passed')
if __name__=='__main__':
    main()
