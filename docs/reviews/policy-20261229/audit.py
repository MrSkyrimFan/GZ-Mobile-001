"""Administrative rehearsal. Pure schedule and dispatch rules. UTC only, no system clock."""
from datetime import datetime, timedelta, timezone

HOUR = timedelta(hours=1)
ZERO = timedelta(0)

def require(ok, reason):
    if not ok:
        raise ValueError(reason)

def utc(s):
    require(isinstance(s, str), 'time missing')
    d = datetime.fromisoformat(s.replace('Z', '+00:00'))
    require(d.tzinfo is not None, 'offset missing')
    return d.astimezone(timezone.utc)

def spans(stops, now):
    out = []
    for pair in stops:
        require(isinstance(pair, (tuple, list)) and len(pair) == 2, 'pause shape')
        a, b = map(utc, pair)
        require(a < b <= now and (not out or a >= out[-1][1]), 'pause order')
        out.append((a, b))
    return out

def active(a, b, pauses):
    require(a <= b, 'inverted interval')
    return b - a - sum((max(ZERO, min(b,y)-max(a,x)) for x,y in pauses), ZERO)

def deadline(start, duration, pauses):
    # Equality is due at the stop. A boundary already reached never moves.
    due = start + duration
    for a,b in pauses:
        if a < due and b > start:
            due += b - max(a,start)
    return due

def baseline(row):
    """Return a proposed copy for the single verified checkpoint. Never persist."""
    stop=utc('2026-12-29T21:37:28.516Z')
    cutoff=utc('2026-12-29T20:12:02.420Z')
    require(not set(row).intersection(('audit_anchor','audit_pauses','boundary_history')), 'already reconciled')
    require(utc(row['resume'])==utc('2026-12-29T20:57:38.261Z') and row['teams']=='main', 'wrong checkpoint')
    require(utc(row['hourly_started'])==utc(row['hourly_completed'])==cutoff, 'check actual auditor')
    proposed=dict(row, audit_anchor='2026-12-28T12:33:49.776Z', audit_pauses=[
        ['2026-12-29T06:09:09.054Z','2026-12-29T06:11:52.758Z'],
        ['2026-12-29T20:46:22.823Z','2026-12-29T20:57:38.261Z']])
    period(proposed,stop)
    return proposed

def period(row, now):
    anchor = utc(row['audit_anchor'])
    pauses = spans(row['audit_pauses'], now)
    require(anchor <= now and all(anchor <= a for a,b in pauses), 'anchor')
    resume = utc(row['resume'])
    require((pauses[-1][1] if pauses else anchor) == resume, 'resume without matching pause')
    begin = utc(row['hourly_started']) if 'hourly_started' in row else None
    end = utc(row['hourly_completed']) if 'hourly_completed' in row else None
    for x in (begin, end):
        if x is not None:
            require(anchor < x <= now and not any(a <= x < b for a,b in pauses), 'start outside active time')
            require(active(anchor, x, pauses) >= HOUR, 'premature')
    require(end is None or (begin is not None and begin >= end), 'invalid coverage')
    # Compute the first scheduled boundary not covered by the last real start.
    base = end or anchor
    next_due = deadline(base, HOUR-active(anchor,base,pauses)%HOUR, pauses)
    pending = begin is not None and begin != end
    require(not pending or begin >= next_due, 'pending before due')
    return next_due, pending, pauses

def resume_copy(row, pause_at, resume_at, now):
    period(row, now)
    a,b = utc(pause_at),utc(resume_at)
    require(utc(row['resume']) < a < b <= now, 'resume sequence')
    require('hourly_started' not in row or utc(row['hourly_started']) < a, 'pause precedes start')
    target = dict(row, resume=resume_at,
                  audit_pauses=[*row['audit_pauses'],[pause_at,resume_at]])
    period(target, now)
    return target

def dispatch(row, actual, now):
    due,pending,pauses = period(row, now)
    start = utc(actual)
    require(not pending and due <= start <= now and start >= utc(row['resume']), 'no eligible dispatch')
    gaps = list(row.get('boundary_history', []))
    while due <= start:
        gaps.append(dict(due=due.isoformat(), actual=actual,
                         late_us=active(due,start,pauses)//timedelta(microseconds=1)))
        due = deadline(due, HOUR, pauses)
    target = dict(row,hourly_started=actual,boundary_history=gaps)
    period(target, now)
    return target

def complete(row, cutoff, now):
    _,pending,_ = period(row, now)
    require(pending and utc(cutoff)==utc(row['hourly_started']), 'completion must match the pending start')
    target = dict(row, hourly_completed=row['hourly_started'])
    period(target, now)
    return target
