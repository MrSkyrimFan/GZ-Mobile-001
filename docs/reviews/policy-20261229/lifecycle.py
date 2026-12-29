"""Offline probes for exclusive claims and the one historical exception."""
import json
from pathlib import Path

class Slot:
    def __init__(self):
        self.held=set()
        self.reserved=[]
        self.reader={}
        self.live=None

    def begin(self,team,run,reader):
        if (team!='Astra 1' or run in self.held or run in self.reader or self.live is not None
            or not reader or not run or self.reserved[:1]!=[(run,reader)]):
            return False
        self.live=self.reserved.pop(0)
        self.reader[run]=reader
        return True

    def end(self,team,run,reader,verified):
        if team!='Astra 1' or self.live!=(run,reader) or verified is not True:
            return False
        self.live=None
        return True

def consume(folder, stop, actor, task, turn):
    # Local isolated demonstration with one authorized finish, no live route.
    if (stop,actor,task,turn)!=('historical stop','A','A76','previously admitted'):
        return False
    try:
        with (Path(folder)/'consumed').open('x') as f:
            json.dump([stop,actor,task,turn],f)
        return True
    except FileExistsError:
        return False
