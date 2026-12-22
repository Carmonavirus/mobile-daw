"""Runs the piano roll script the plugin installed, with a stand-in for FL Studio's flpianoroll
module that only has the documented calls (FL's manual: Piano roll scripting API).
Usage: python3 paste-script-test.py <scratch folder used by photo-plugin-test>"""
import json
import pathlib
import sys
import types

EXPECTED = {(85, 56, 8), (83, 16, 9), (83, 48, 9), (81, 0, 9), (81, 32, 16), (80, 24, 9), (76, 8, 16), (69, 32, 32),
            (68, 0, 32), (47, 32, 32), (45, 16, 16), (42, 0, 16)}


class Note:
    __slots__ = ("number", "time", "length", "velocity")


class Score:
    PPQ = 960  # FL can be set to other values than the plugin's 96

    def __init__(self):
        self.notes = [Note()]

    def clearNotes(self, all=False):
        assert all
        self.notes = []

    def addNote(self, note):
        assert isinstance(note.number, int) and isinstance(note.time, int) and isinstance(note.length, int)
        assert 0 < note.velocity <= 1
        self.notes.append(note)


class ScriptDialog:
    def __init__(self, title, description):
        self.text, self.values = description, {}

    def addInputCheckbox(self, name, value):
        self.values[name] = value

    def getInputValue(self, name):
        return self.values[name]


folder = pathlib.Path(sys.argv[1]) / "FL Studio" / "Settings" / "Piano roll scripts"
flp = types.ModuleType("flpianoroll")
flp.Note, flp.ScriptDialog, flp.score = Note, ScriptDialog, Score()
sys.modules["flpianoroll"] = flp
script = {}
exec(compile((folder / "Paste photo notes.pyscript").read_text(encoding="utf-8"), "Paste photo notes.pyscript", "exec"), script)


def pasted():
    return {(n.number, n.time * 4 // Score.PPQ, n.length * 4 // Score.PPQ) for n in flp.score.notes if hasattr(n, "number")}


form = script["createDialog"]()
assert "12 notes, 4 bars" in form.text, form.text
script["apply"](form)
assert pasted() == EXPECTED and len(flp.score.notes) == 13, "adds the notes to what's there"
form.values = {k: 1 for k in form.values}
script["apply"](form)
assert pasted() == EXPECTED and len(flp.score.notes) == 12, "or replaces it"
(folder / "Mobile DAW photo notes.json").unlink()
assert "Nothing copied yet" in script["createDialog"]().text
script["apply"](form)
assert len(flp.score.notes) == 12, "with nothing copied it leaves the piano roll alone"
print("paste script test passed")
