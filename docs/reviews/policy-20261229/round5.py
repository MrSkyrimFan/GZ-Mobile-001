"""Replay transition history and progress identity on the public clock interface."""
from pathlib import Path
import sys,itertools
from datetime import timedelta, timezone
sys.path.insert(0,str(Path(__file__).resolve().parent))
from round4 import brief,d,t,iso,key,opened,held,rel,closed,done,hold,check

def stamp(x):
    return x.isoformat().replace('+00:00','Z')

def lifecycle():
    trials=0
    for phase in ('deferral','outcome'):
        k,start,before=(key,t('18:00:44.790'),{}) if phase=='deferral' else (
            opened,t('18:08:00'),dict(choices=held(),releases=[rel]))
        for minute in (5,10,15):
            due=start+timedelta(minutes=minute)
            end=due+timedelta(seconds=60)
            choices=(held(dict(hold,at=stamp(end))) if phase=='deferral' else
                     closed(dict(done,when=stamp(end))))
            base=[dict(binding=k,minute=m,verified=True,when=stamp(start+timedelta(minutes=m)))
                  for m in (5,10,15) if m<minute]
            def sample(now,changes):
                return brief(stamp(now)[11:-1],**changes)
            for offset in (-1,0,5,60,61,None):
                actions=list(base)
                ack=[]
                if offset is not None:
                    observation=due+timedelta(seconds=offset)
                    actions.append(dict(binding=k,minute=minute,verified=True,when=stamp(observation)))
                    if 0<offset<=60:
                        previous=sample(observation,dict(before,actions=actions))
                        original=previous['management_unreviewed'][0]
                        ack=[dict(id=original,when=stamp(observation),verified=True,proof='read')]
                out=sample(end+timedelta(seconds=1),
                           dict(before,actions=actions,choices=choices,acknowledgments=ack))
                hist=out['management_history']
                if offset in (5,60):
                    check(hist==previous['management_history'] and not out['management_due'],'retain exact late action')
                elif offset in (-1,0):
                    check(not hist and not out['management_due'],'timely')
                else:
                    check(len(hist)==1 and d.utc(next(iter(hist.values()))['observed'])==end and
                          len(out['management_unreviewed'])==1,'transition witnesses missing action')
                trials+=1
    return trials

def progress():
    count=0
    when=t('17:00:00')
    p=dict(result='checkpoint',when=iso('17:00:00'))
    k=d.fingerprint(['progress',p])
    for zone,us,mask in itertools.product((-8,-1,0,1,5.5,12),(0,123000),range(4)):
        origin=when+timedelta(microseconds=us)
        x=dict(p,when=stamp(origin))
        key1=d.progress_id(x)
        if not us:
            check(k==key1,'reference key')
        equivalent=origin.astimezone(timezone(timedelta(hours=zone))).isoformat(timespec='milliseconds')
        acts=[dict(binding=key1,minute=m,verified=True,when=stamp(origin+timedelta(minutes=m)))
              for i,m in enumerate((30,60)) if mask&(1<<i)]
        expected=brief('18:16:00',messages=[],progress=x,actions=acts)
        actual=brief('18:16:00',messages=[],progress=dict(x,when=equivalent),actions=acts)
        check(actual==expected and len(actual['management_due'])==2-mask.bit_count(),'same progress')
        for other in [dict(x,result='different'),dict(x,when=stamp(origin+timedelta(microseconds=1)))]:
            changed=brief('18:16:00',messages=[],progress=other,actions=acts)
            new=d.progress_id(other)
            check(new!=key1 and {new+'/30',new+'/60'}<=set(changed['management_due']),'different progress')
        count+=1
    return count

if __name__=='__main__':
    print(lifecycle(),'transition checks and',progress(),'progress combinations passed')
