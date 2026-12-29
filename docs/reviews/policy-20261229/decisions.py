"""Offline handback model for authenticated inputs. Never issues an operation.
The caller verifies source, authority and custody. Digests here test equality only.
"""
from datetime import timedelta
import hashlib, json
from audit import active, deadline, spans, utc

def fingerprint(obj):
    return hashlib.sha256(json.dumps(obj,sort_keys=True,ensure_ascii=False,separators=(',',':'),
                                     allow_nan=False).encode()).hexdigest()

def text_id(s):
    return hashlib.sha256(s.encode()).hexdigest()

def supplied(s):
    return isinstance(s,str) and bool(s.strip())

def origin(v,now):
    try:
        val = utc(v)
        return val if val <= now else None
    except (ValueError, OverflowError, TypeError):
        return None

def progress_id(record):
    # Stable across equivalent time zones and fractional spellings. A new instant
    # or result denotes a different interval, unlike the timestamp on a release.
    when=utc(record['when']).isoformat().replace('+00:00','Z')
    return fingerprint(['progress',dict(record,when=when)])

def identity(e):
    return e['run'],e['decision'],e['occurrence']

FIELDS = ('run','decision','occurrence','revision','inputs','scope','owner','recipient','grant','authority','return_id')
def binding(e):
    if not isinstance(e,dict):
        return None
    if any(not supplied(e.get(k)) for k in FIELDS if k not in ('inputs','occurrence')):
        return None
    if type(e.get('occurrence')) is not int or e['occurrence'] <= 0:
        return None
    if not isinstance(e.get('inputs'),(list,tuple)) or not e['inputs'] or not all(map(supplied,e['inputs'])):
        return None
    return fingerprint([e[k] for k in FIELDS])

def hold_id(option):
    # Claim occurrence, responsible party, condition, evidence and proof stay bound.
    # Time participates in chronology and lateness only. Preserve the source unchanged.
    return fingerprint({k:v for k,v in option.items() if k!='at'})

def release_id(receipt):
    return fingerprint({k:v for k,v in receipt.items() if k!='when'})

def recover(messages, prior, intake, now):
    """Use a verified source map, not an alias, to attach scoped returns.
    Preserve original records for a human when recognition is unsafe.
    """
    book, review, changes = {}, [], []
    def retain(e):
        if binding(e) is None:
            review.append(('unbound record',e))
            return
        k=identity(e)
        t=origin(e.get('at'),now)
        if t is None:
            review.append(('origin unknown',e))
        old=book.get(k)
        if old is None:
            book[k]=dict(e)
            return
        prev=origin(old.get('at'),now)
        if binding(old)!=binding(e) or e.get('evidence_conflict'):
            old['evidence_conflict']=True
        if prev!=t or binding(old)!=binding(e):
            review.append(('conflicting originals',[dict(old),e]))
            old['conflict']=True
        valid=[v for v in [prev,t] if v is not None]
        old['at']=min(valid).isoformat() if valid else None
        if e.get('uncertain',False) is not False:
            old['uncertain']=True
        if e.get('conflict',False) is not False:
            old['conflict']=True
    for e in prior:
        retain(e)
    # Validate separately before ordering. Re-read unknown or changed bodies in full.
    clean=[]
    for row in messages:
        if not isinstance(row,dict):
            review.append(('bad receipt',row))
            continue
        t=origin(row.get('when'),now)
        spec=intake.get(row.get('source')) if supplied(row.get('source')) else None
        if (spec is None or not supplied(row.get('text')) or text_id(row['text'])!=spec['text_sha256']
                or row.get('full_input_sha256')!=spec.get('full_input_sha256')
                or not supplied(spec.get('full_input_sha256'))):
            review.append(('body needs reader',row))
            if spec:
                changes.append(spec['binding'])
            continue
        if t is None or t!=origin(spec['when'],now):
            review.append(('time needs reader',row))
            continue
        clean.append((t,row,spec))
    for t,row,spec in sorted(clean,key=lambda v:v[0]):
        if spec['type']=='result':
            event=dict(spec['claim'],at=t.isoformat(),decision='adoption')
            if binding(event)!=spec['binding']:
                review.append(('unmatched result',row))
                changes.append(spec['binding'])
            else:
                retain(event)
        elif spec['type'] in ('accept','readback'):
            targets=[e for e in book.values() if binding(e)==spec['binding']]
            if len(targets)!=1 or origin(targets[0].get('at'),now) is None or t<origin(targets[0]['at'],now):
                review.append(('unmatched disposition',row))
                changes.append(spec['binding'])
            elif spec['type']=='accept':
                targets[0]['technical']='scope only'
        else:
            review.append(('unrecognized',row))
    for item in book.values():
        if binding(item) in changes:
            item['conflict']=True
            item['evidence_conflict']=True
    return list(book.values()),review

def decision(e,choice):
    if binding(e) is None:
        return 'incomplete'
    if e.get('uncertain',False) is not False or (isinstance(choice,dict) and choice.get('uncertain',False) is not False):
        return 'retain custody'
    if e.get('conflict',False) is not False:
        return 'reader reconciliation'
    if not isinstance(choice,dict):
        return 'Main decision'
    if choice.get('binding')!=binding(e):
        return 'changed inputs'
    if 'missing' in choice:
        return 'deferred' if all(supplied(choice.get(k)) for k in ('missing','responsible','on')) and choice.get('verified') is True else 'incomplete'
    if e['authority']!='integration' or choice.get('permission') is not True:
        return 'withheld'
    if choice.get('verified') is not True:
        return 'proof needed'
    return 'separate gates only'


def assess(events,choices,actions,releases,now,pauses=(),progress=None):
    """Recompute from retained evidence at every read. A hold is retained until its release.
    Release and closure evidence must be replayed with the claim across reloads.
    """
    periods=spans(pauses,now)
    alerts,issues,future=set(),set(),[]
    keep,ages,states={}, {}, {}
    history={}
    matched_outcomes=set()
    def missed(key,reason,minute,due,observed,proof):
        issue=(key,reason,minute)
        record=dict(binding=key,reason=reason,minute=minute,due=due.isoformat(),
                    observed=observed.isoformat(),proof=proof)
        history[fingerprint(record)]=record
        issues.add(issue)
    def window(key,start,relevant,minutes):
        ages[key]=(now-start,active(start,now,periods))
        for m in minutes:
            due=deadline(start,timedelta(minutes=m),periods)
            stamp=relevant.get(m)
            if stamp is not None:
                if stamp>due:
                    missed(key,'late',m,due,stamp,'action')
            elif due>now:
                future.append(due)
            else:
                alerts.add((key,m))
    acts={}
    for i,a in enumerate(actions):
        if not isinstance(a,dict) or a.get('verified') is not True or not supplied(a.get('binding')) or type(a.get('minute')) is not int:
            issues.add(('unverified action',i))
            continue
        stamp=origin(a.get('when'),now)
        if a.get('uncertain',False) is not False:
            issues.add(('uncertain action',i))
            continue
        if stamp is None or any(x<=stamp<y for x,y in periods):
            issues.add(('bad action time',i))
            continue
        acts.setdefault(a['binding'],[]).append((a['minute'],stamp))
    valid=set()
    def handled(key,start,mins):
        valid.add(key)
        proof={}
        for kind,t in acts.get(key,[]):
            if t<start or kind not in mins:
                issues.add((key,'unmatched action',kind))
            else:
                proof[kind]=min(proof.get(kind,t),t)
        return proof
    def interval_end(key,start,end,reason,evidence):
        before=handled(key,start,(5,10,15))
        for minute in (5,10,15):
            due=deadline(start,timedelta(minutes=minute),periods)
            stamp=before.get(minute)
            if stamp is not None and stamp<=end:
                if stamp>due:
                    missed(key,'late',minute,due,stamp,'action')
            elif due<end:
                missed(key,reason,minute,due,end,evidence)
    for e in events:
        key=binding(e)
        if not key:
            issues.add(('unbound decision',fingerprint(e)))
            keep[fingerprint(e)]=e
            continue
        opt=choices.get(identity(e))
        status=decision(e,opt)
        t=origin(e.get('at'),now)
        keep[key]=e
        if t is None:
            issues.add((key,'origin unknown'))
            states[key]='incomplete'
            continue
        start=t
        if status=='deferred':
            held=origin(opt.get('at'),now)
            if held is None or held<t or any(a<=held<b for a,b in periods):
                status='incomplete'
            else:
                # Preserve prior missed boundaries as history even after valid deferral.
                interval_end(key,t,held,'missed before deferral',hold_id(opt))
                candidates=[]
                for r in releases:
                    if not isinstance(r,dict) or r.get('binding')!=key:
                        continue
                    x=origin(r.get('when'),now)
                    if (x is not None and x>=held and r.get('verified') is True and
                        not any(a<=x<b for a,b in periods) and r.get('uncertain',False) is False and
                        r.get('on')==opt['on'] and r.get('responsible')==opt['responsible']
                        and r.get('hold')==hold_id(opt) and supplied(r.get('proof'))):
                        candidates.append((x,release_id(r)))
                    else:
                        issues.add((key,'check release'))
                if len(set(candidates))>1 or (key,'check release') in issues:
                    status='reader reconciliation'
                    issues.add((key,'release conflict'))
                elif candidates:
                    start,proof=min(candidates)
                    status='released decision due'
                    key=fingerprint([key,'released',hold_id(opt),proof])
        outcome_id=('outcome',key)
        disposition=choices.get(outcome_id)
        if outcome_id in choices:
            matched_outcomes.add(outcome_id)
            if not isinstance(disposition,dict) or disposition.get('binding')!=key:
                issues.add((key,'check outcome binding'))
                status='reader reconciliation'
            elif disposition.get('uncertain') is not False:
                # An unverified account of a possible effect also requires custody.
                status='retain custody'
                issues.add((key,'uncertain outcome'))
        if (status in ('released decision due','separate gates only') and isinstance(disposition,dict)
                and disposition.get('binding')==key and disposition.get('verified') is True
                and disposition.get('type')=='decision recorded' and supplied(disposition.get('evidence'))
                and disposition.get('uncertain') is False):
            end=origin(disposition.get('when'),now)
            if end is not None and start<=end and not any(a<=end<b for a,b in periods):
                interval_end(key,start,end,'missed before disposition',disposition['evidence'])
                del keep[binding(e)]
                states[binding(e)]='disposition retained'
                continue
        if outcome_id in choices and status!='retain custody':
            issues.add((key,'outcome needs review'))
            status='reader reconciliation'
        states[binding(e)]=status
        if status=='deferred':
            continue
        proof=handled(key,start,(5,10,15))
        if status in ('reader reconciliation','retain custody'):
            # Do not use a prior clearance while the record itself is contested.
            # A pure time correction may still retain independently verified actions.
            if e.get('evidence_conflict') or status=='retain custody' or (key,'release conflict') in issues:
                proof={}
        window(key,start,proof,(5,10,15))
        if status in ('retain custody','reader reconciliation','incomplete','changed inputs'):
            issues.add((key,status))
    if progress is not None:
        t=origin(progress.get('when'),now) if isinstance(progress,dict) else None
        if t is None or not supplied(progress.get('result')):
            issues.add(('progress unknown',))
        else:
            key=progress_id(progress)
            window(key,t,handled(key,t,(30,60)),(30,60))
    for oid in choices:
        if oid[:1]==('outcome',) and oid not in matched_outcomes:
            issues.add(('unmatched outcome',fingerprint(oid)))
    for key in set(acts)-valid:
        issues.add((key,'stale handling'))
    return dict(alerts=alerts,issues=issues,next_due=min(future,default=None),keep=keep,age=ages,states=states,
                history=history)

def reconcile(messages,prior,intake,now,**kwargs):
    events,review=recover(messages,prior,intake,now)
    out=assess(events,now=now,**kwargs)
    out['review']=review
    return out

def clock_brief(now,data,pauses):
    """The caller supplies a private, complete, verified snapshot on each observation."""
    intake=data['intake']
    choices={}
    for item in data['choices']:
        key=tuple(item['id'])
        if key in choices:
            raise ValueError('Conflicting choices require a full read')
        choices[key]=item['value']
    result=reconcile(data['messages'],data['prior'],intake,now,pauses=pauses,
                     progress=data['progress'],actions=data['actions'],
                     releases=data['releases'],choices=choices)
    brief=dict(management_due=[f'{key}/{m}' for key,m in sorted(result['alerts'])],
               management_ages_us={key:[x//timedelta(microseconds=1) for x in times]
                                   for key,times in result['age'].items()},
               management_keep=sorted(result['keep']),
               management_states=result['states'],
               management_issues=sorted(result['issues'],key=str),
               management_review=[reason for reason,_ in result['review']])
    historical=result['history']
    acknowledgments=set()
    for entry in data.get('acknowledgments',[]):
        if not isinstance(entry,dict) or not supplied(entry.get('id')):
            continue
        record=historical.get(entry['id'])
        stamp=origin(entry.get('when'),now)
        if (record and stamp and utc(record['observed'])<=stamp and entry.get('verified') is True
            and entry.get('uncertain',False) is False and supplied(entry.get('proof'))
            and not any(x<=stamp<y for x,y in spans(pauses,now))):
            acknowledgments.add(entry['id'])
    brief['management_history']=historical
    brief['management_unreviewed']=sorted(set(historical)-acknowledgments)
    history_rows={(x['binding'],x['reason'],x['minute']) for x in historical.values()}
    if result['review'] or result['issues']-history_rows or brief['management_unreviewed']:
        brief['management_due'].append('review retained exceptions')
    if result['next_due']:
        brief['next_management_utc']=result['next_due'].isoformat()
    return brief
