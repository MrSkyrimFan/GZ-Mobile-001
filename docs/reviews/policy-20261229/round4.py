"""Independent review regressions. Compare published R3 before applying the R4 changes."""
from pathlib import Path
import sys,json
sys.path.insert(0,str(Path(__file__).resolve().parent))
import decisions as d
from recheck import snapshot, t, iso, check

rows=json.loads(Path(__file__).with_name('receipts.json').read_bytes())
data=snapshot(rows)
key=data['intake']['reader']['binding']
event=dict(data['intake']['reader']['claim'],decision='adoption',at=rows[0]['when'])
def decision(e,opt):
    return dict(id=list(d.identity(e)),value=opt)
def outcome(k,o):
    return dict(id=['outcome',k],value=o)
def handle(k):
    return [dict(binding=k,verified=True,minute=m,when=iso(f'18:{m:02}:44.790')) for m in (5,10,15)]
def brief(stamp,**extra):
    return d.clock_brief(t(stamp),json.loads(json.dumps(dict(data,**extra))),[])
hold=dict(binding=key,verified=True,missing='separate grant',on='verified disposition',
          responsible='Main',at=iso('18:03:00'))
hold_id=getattr(d,'hold_id',d.fingerprint)
release_id=getattr(d,'release_id',d.fingerprint)
rel=dict(binding=key,hold=hold_id(hold),when=iso('18:08:00'),verified=True,
         responsible='Main',on=hold['on'],proof='synthetic proof')
opened=d.fingerprint([key,'released',hold_id(hold),release_id(rel)])
done=dict(binding=opened,type='decision recorded',evidence='synthetic disposition',
          verified=True,uncertain=False,when=iso('18:11:00'))
def held(opt=hold):
    return [decision(event,opt)]
def closed(o=done,h=hold):
    return [*held(h),outcome(opened,o)]

def probes():
    def show(out):
        return [list(out['management_states'].values()),
                [s.split('/')[-1] for s in out['management_due']],out.get('next_management_utc')]
    early='18:12:10.133'
    actions=handle(key)
    yield 'uncertain',show(brief(early,choices=closed(dict(done,uncertain=True)),releases=[rel]))
    good=dict(event,authority='integration')
    k=d.binding(good)
    for flag in [True,False]:
        choices=[decision(good,dict(binding=k,permission=True,verified=True)),
                 outcome(k,dict(done,binding=k,uncertain=True,verified=flag,when=iso('18:15:50')))]
        yield 'uncertain grant '+str(flag),show(brief('18:16:00',messages=[],prior=[good],actions=handle(k),choices=choices))
    yield 'bad copy',show(brief(early,actions=actions[1:2],messages=[*rows,dict(rows[2],when=None)]))
    same=dict(rel,when='2026-12-29T18:08:00+00:00')
    yield 'equal instant',show(brief('18:24:00',choices=closed(),releases=[same]))
    for stamp in ('18:16:00','18:59:00'):
        yield 'late hold',show(brief(stamp,choices=held(dict(hold,at=iso('18:06:00')))))
        yield 'late disposition',show(brief(stamp,choices=closed(dict(done,when=iso('18:13:01'))),releases=[rel]))
    yield 'next wait',show(brief('18:10:42',actions=[actions[0],dict(actions[1],when=iso('18:10:40'))]))
def regressions():
    cases=list(probes())
    for _,(states,due,_) in cases[:3]:
        check(states==['retain custody'] and 'review retained exceptions' in due,'uncertain')
    check(cases[3][1][1]==['5','review retained exceptions'],'time only')
    check(cases[4][1]==[['disposition retained'],[],None],'same instant')
    check(cases[-1][1][2]==t('18:15:44.790').isoformat(),'unhandled threshold')
    for fixture in [dict(choices=held(dict(hold,at=iso('18:06:00')))),
                    dict(choices=closed(dict(done,when=iso('18:13:01'))),releases=[rel]),
                    dict(actions=[dict(handle(key)[0],when=iso('18:06:00')),*handle(key)[1:]])]:
        first=brief('18:16:00',**fixture)
        check(len(first['management_unreviewed'])==1 and first['management_due']==['review retained exceptions'],'record miss')
        ack=dict(id=first['management_unreviewed'][0],when=iso('18:16:05'),proof='review record',verified=True)
        for bad in [dict(ack,id='elsewhere'),dict(ack,verified=False),dict(ack,proof=''),dict(ack,uncertain=True),
                    dict(ack,when=iso('18:04:00')),dict(ack,when=iso('19:00:00'))]:
            check(brief('18:59:00',acknowledgments=[bad],**fixture)['management_due'],'unsupported acknowledgment')
        acknowledged=brief('18:59:00',acknowledgments=[ack],**fixture)
        check(acknowledged['management_history']==first['management_history'] and
              not acknowledged['management_due'] and not acknowledged['management_unreviewed'],'once')
        changed=brief('18:59:00',acknowledgments=[ack],choices=held(dict(hold,at=iso('18:07:00'))))
        check(changed['management_due'],'no acknowledgment transfer')
        live=brief('18:59:00',acknowledgments=[ack],progress=dict(result='X',when=iso('17:58:00')),**fixture)
        check(len(live['management_due'])==2,'other live alerts')
    actions=[dict(binding=opened,minute=m,verified=True,when=iso(f'18:{m+8:02}:00')) for m in (5,10,15)]
    for date in [iso('18:08:00'),'2026-12-29T18:08:00+00:00','2026-12-29T13:08:00-05:00']:
        h=dict(hold,at='2026-12-29T18:03:00+00:00')
        fresh=dict(rel,when=date)
        for choice,events in [(closed(h=h),[]),(held(h),actions)]:
            for release in [[fresh],[rel,fresh]]:
                v=brief('18:24:00',choices=choice,releases=release,actions=events)
                check(not v['management_due'] and not v['management_issues'],'equal spellings')
    earlier=dict(rel,when=iso('18:07:59'))
    v=brief('18:24:00',choices=held(),releases=[earlier],actions=actions)
    check(len(v['management_history'])==3 and not any(x.startswith(opened) for x in v['management_due']),'corrected lateness')
    check(not brief('18:24:00',choices=closed(),releases=[earlier])['management_keep'],'valid correction')
    for release in [[rel,earlier],[dict(rel,proof='new')],[dict(rel,when=iso('18:11:01'))]]:
        v=brief('18:24:00',choices=closed(),releases=release)
        check(v['management_due'] and v['management_keep'],'conflict, changed proof or inverted chronology')
    for bad in [None,'bad','2026-12-29T18:05:41',iso('21:00:00')]:
        for r in rows:
            v=brief('18:16:00',messages=[dict(r,when=bad),*rows],actions=handle(key))
            check(v['management_due']==['review retained exceptions'],'malformed duplicate')
    bad=dict(rows[2],text=rows[2]['text']+' HOLD',when=None)
    check(len(brief('18:16:00',messages=[*rows,bad],actions=handle(key))['management_due'])==4,'changed body overrides')
    print('R4 uncertain custody, time-only duplicates, stable release, miss acknowledgment and earliest unhandled wait passed')
if __name__=='__main__':
    regressions()
