"""Validated agent messages, tool argument schemas, and the advertised tool catalog."""
import json
from typing import Literal
from pydantic import Field, model_validator
from .schemas import StrictModel, Tag, MODEL_ID_PATTERN
from .providers import unique_object


class SearchArgs(StrictModel):
    query: str = Field(default="", max_length=80)
    tag: Tag | None = None
    limit: int = Field(default=5, ge=1, le=10)


class ReadArgs(StrictModel):
    id: int = Field(gt=0)


class ReadNoteArgs(ReadArgs):
    offset: int = Field(default=0, ge=0, le=60000)


class PropertiesArgs(ReadArgs):
    title: str | None = Field(default=None, max_length=120)
    tags: list[Tag] | None = Field(default=None, max_length=8)
    pinned: bool | None = None
    folder_id: int | None = Field(default=None, ge=0)
    color: Literal["yellow", "blue", "white", "green", "red"] | None = None
    reminder_at: str | None = Field(default=None, pattern=r"^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:Z|[+-]\d\d:\d\d)$")

    @model_validator(mode="after")
    def has_change(self):
        if not (self.model_fields_set - {"id"}):
            raise ValueError("empty property change")
        if any(getattr(self, name) is None for name in self.model_fields_set - {"id", "reminder_at"}):
            raise ValueError("only reminder_at may be null (clear reminder)")
        return self


class ChecklistArgs(ReadArgs):
    line: int = Field(ge=1, le=60000)
    checked: bool | None = None
    text: str | None = Field(default=None, max_length=1000)
    remove: bool = False

    @model_validator(mode="after")
    def valid_edit(self):
        if self.remove and (self.checked is not None or self.text is not None):
            raise ValueError("remove or edit, not both")
        if not self.remove and self.checked is None and self.text is None:
            raise ValueError("empty checklist edit")
        if self.text is not None and (not self.text.strip() or "\n" in self.text or "\r" in self.text):
            raise ValueError("single nonblank task required")
        return self


class TextEditArgs(ReadArgs):
    find: str = Field(min_length=1, max_length=1200)
    replacement: str = Field(max_length=4000)
    replace_all: bool = False


class AttachmentArgs(ReadArgs):
    index: int = Field(ge=1, le=10)


class CreateArgs(StrictModel):
    title: str = Field(min_length=1, max_length=120)
    body: str = Field(min_length=1, max_length=12000)
    checklist: bool = False
    tags: list[Tag] = Field(default_factory=list, max_length=8)
    source_ids: list[int] = Field(default_factory=list, max_length=3)


class TagsArgs(ReadArgs):
    tags: list[Tag] = Field(min_length=1, max_length=8)


class InputArgs(StrictModel):
    pass


class Choice(StrictModel):
    id: str = Field(pattern=r"^[A-Za-z0-9_-]{1,32}$")
    label: str = Field(min_length=1, max_length=60)
    description: str = Field(default="", max_length=150)


class AskArgs(StrictModel):
    question: str = Field(min_length=1, max_length=300)
    options: list[Choice] = Field(min_length=2, max_length=5)
    multiple: bool = False

    @model_validator(mode="after")
    def unique_choices(self):
        if len({item.id for item in self.options}) != len(self.options):
            raise ValueError("duplicate choices")
        return self


class MapNode(StrictModel):
    id: str = Field(pattern=r"^[A-Za-z0-9_-]{1,32}$")
    parent: str | None
    text: str = Field(min_length=1, max_length=80)

    @model_validator(mode="after")
    def text_limit(self):
        if not self.text.strip() or len(self.text.encode("utf-16-le")) // 2 > 80:
            raise ValueError("node text too long or blank")
        return self


class MindMapArgs(StrictModel):
    title: str = Field(min_length=1, max_length=120)
    nodes: list[MapNode] = Field(min_length=1, max_length=60)
    tags: list[Tag] = Field(default_factory=list, max_length=8)
    source_ids: list[int] = Field(default_factory=list, max_length=3)

    @model_validator(mode="after")
    def tree(self):
        nodes = {node.id: node for node in self.nodes}
        if len(nodes) != len(self.nodes) or sum(n.parent is None for n in self.nodes) != 1:
            raise ValueError("invalid map roots or ids")
        for node in self.nodes:
            seen = set()
            while node is not None:
                if node.id in seen or len(seen) >= 6:
                    raise ValueError("map cycle or depth")
                seen.add(node.id)
                if node.parent is not None and node.parent not in nodes:
                    raise ValueError("unknown parent")
                node = nodes.get(node.parent)
        return self


class UpdateArgs(ReadArgs):
    mode: Literal["append", "replace"]
    body: str = Field(default="", max_length=12000)
    title: str | None = Field(default=None, max_length=120)
    checklist: bool = False
    nodes: list[MapNode] | None = Field(default=None, min_length=1, max_length=60)

    @model_validator(mode="after")
    def valid_content(self):
        if self.nodes is not None:
            if self.mode != "replace" or self.checklist:
                raise ValueError("map replacement only")
            MindMapArgs(title=self.title or "map", nodes=self.nodes)
        elif self.mode == "append" and not self.body.strip():
            raise ValueError("body required")
        return self


class SetMapArgs(ReadArgs):
    nodes: list[MapNode] = Field(min_length=1, max_length=60)

    @model_validator(mode="after")
    def valid_map(self):
        MindMapArgs(title="map", nodes=self.nodes)
        return self


ARGUMENTS = {"search_notes": SearchArgs, "read_note": ReadNoteArgs, "create_note": CreateArgs, "merge_note_tags": TagsArgs, "update_note": UpdateArgs}
ARGUMENTS.update(read_input=InputArgs, preview_mind_map=MindMapArgs, create_mind_map=MindMapArgs, set_note_mind_map=SetMapArgs, ask_user=AskArgs)
ARGUMENTS.update(set_note_properties=PropertiesArgs, edit_checklist_item=ChecklistArgs,
                 edit_note_text=TextEditArgs, remove_attachment=AttachmentArgs,
                 delete_note=ReadArgs, restore_note=ReadArgs, remove_mind_map=ReadArgs,
                 list_recycled=SearchArgs, list_folders=InputArgs)
DESCRIPTIONS = {
    "preview_mind_map": "Display a graphical mind-map preview in chat without saving or changing notes. ALWAYS use this for mind-map requests after reading sources. Supply title, structured nodes and source_ids. The user decides whether to insert this exact preview using the native button. Do not substitute a plain text outline.",
    "search_notes": "Find active notes locally by title/body keyword and/or tag, most recent first. Empty query lists recent notes. Returns IDs/titles/previews, not full bodies.",
    "read_note": "Read a searched/current note, including version, title, body, map, numbered checklist lines, attachment NAMES, folder, tags, pin, color and reminder. offset pages long notes in 3000-character excerpts. Truncated notes allow exact edit_note_text, never a complete rewrite.",
    "create_note": "Save a new TEXT note only when the native destination permits a new note. Never use this for mind maps or to evade an in-place update. A summary is a chat reply unless the user explicitly asks to save it. Supply source_ids after reading sources. checklist=true requires each task line to begin with □ or √. Do not invent facts.",
    "merge_note_tags": "Actually ADD the selected existing tags to an already-read active note. Keeps its current content and all existing tags. Never removes tags.",
    "read_input": "Read the user-reviewed text attached from an image or selected text. No image is uploaded. Call before organizing attached text. Truncated input cannot be treated as complete.",
    "create_mind_map": "Create a NEW editable mind-map note only for explicitly requested new notes, independent attached text, or multiple sources. For an existing single note use set_note_mind_map to attach the map in place, preserving prose. One root, 60 nodes, 6 levels maximum.",
    "set_note_mind_map": "Attach or regenerate an editable mind map INSIDE an already-read original note. Preserves its ID, title, prose, checklist completion and tags. Version checked and undoable. Never creates another note. Flat nodes form one connected tree with one null-parent root, unique ids, at most 60 nodes and 6 levels.",
    "ask_user": "Pause and show 2-5 selectable choices, one question at a time. multiple=true permits multi-selection. Call alone. Finish ALL questions before any write. Await the actual user's selection; never simulate it.",
    "update_note": "Append or PROPOSE a replacement for an already-read note. Replacements pause in a native REFERENCE preview; nothing changes until the real user adopts or saves a copy. Call alone. Preserve an attached map. For existing checklist item edits use edit_checklist_item to preserve completion.",
    "set_note_properties": "Propose changes to title, complete tags, pinned state, folder, background color or reminder. Native review before applying, with undo. Unspecified fields stay unchanged. reminder_at is an absolute ISO8601 datetime with timezone, null clears it. list_folders before using nonzero folder_id. Call alone.",
    "edit_checklist_item": "Propose an edit to an existing numbered checklist line (1-based as in read_note). Toggle checked, change text or remove one item. Preserves other lines and their completion. Native reference preview; call alone.",
    "edit_note_text": "Propose an exact find/replacement while preserving ALL other text, including long notes. Read source first; find must actually exist. If it occurs more than once, narrow find or explicitly choose replace_all. Native reference preview; call alone.",
    "remove_attachment": "Propose removal of one numbered attachment REFERENCE. Never deletes or opens the original file. Native review and undo; call alone.",
    "delete_note": "Move an already-read note to the recoverable recycle bin after native confirmation. Preserves content, map and attachment references; undo/restore supported. Does not permanently delete or delete a folder. Call alone.",
    "restore_note": "Restore an already-read recycled note discovered through list_recycled. Native confirmation and undo; restores original folder if available, otherwise root. Call alone.",
    "remove_mind_map": "Propose removal of only the map, keeping prose and the note itself; native review and undo. Call alone.",
    "list_recycled": "Find notes in recycle bin by title/body keyword and optional tag; returns IDs/titles, not original files. Read the selected note before restore.",
    "list_folders": "List up to 50 active user folders by ID/name/parent. Root folder is 0. Does not create/delete folders.",
}
TOOLS = [{"type": "function", "function": {"name": name, "description": DESCRIPTIONS[name],
          "parameters": schema.model_json_schema()}} for name, schema in ARGUMENTS.items()]



class ToolFunction(StrictModel):
    name: Literal["preview_mind_map", "search_notes", "read_note", "create_note", "merge_note_tags", "read_input", "create_mind_map", "set_note_mind_map", "ask_user", "update_note", "set_note_properties", "edit_checklist_item", "edit_note_text", "remove_attachment", "delete_note", "restore_note", "remove_mind_map", "list_recycled", "list_folders"]
    arguments: str = Field(max_length=30000)


class ToolCall(StrictModel):
    id: str = Field(min_length=1, max_length=120)
    type: Literal["function"] = "function"
    function: ToolFunction

    @model_validator(mode="after")
    def valid_arguments(self):
        args = json.loads(self.function.arguments, object_pairs_hook=unique_object)
        ARGUMENTS[self.function.name].model_validate(args)
        return self


class AgentMessage(StrictModel):
    role: Literal["user", "assistant", "tool"]
    content: str | None = Field(default=None, max_length=24000)
    tool_calls: list[ToolCall] | None = Field(default=None, max_length=3)
    tool_call_id: str | None = Field(default=None, max_length=120)


class AgentRequest(StrictModel):
    request_id: str = Field(pattern=r"^[A-Za-z0-9-]{16,64}$")
    model: str | None = Field(default=None, pattern=MODEL_ID_PATTERN)
    analysis_mode: Literal["extract", "merge", "final"] | None = None
    messages: list[AgentMessage] = Field(min_length=1, max_length=40)

    @model_validator(mode="after")
    def valid_sequence(self):
        if self.analysis_mode is not None and (len(self.messages) != 1
                or self.messages[0].role != "user" or self.messages[0].tool_calls
                or len(self.messages[0].content or "") > 10000):
            raise ValueError("library analysis requires one bounded data message")
        pending = set()
        used_ids = set()
        for message in self.messages:
            if message.role == "tool":
                if message.tool_call_id not in pending or message.tool_calls:
                    raise ValueError("unmatched tool result")
                pending.remove(message.tool_call_id)
            else:
                if pending or message.tool_call_id:
                    raise ValueError("incomplete tool results")
                if message.role == "user" and (not message.content or message.tool_calls):
                    raise ValueError("invalid user message")
                if message.tool_calls:
                    pending = {call.id for call in message.tool_calls}
                    if len(pending) != len(message.tool_calls) or used_ids.intersection(pending):
                        raise ValueError("duplicate calls")
                    used_ids.update(pending)
        if pending or self.messages[0].role != "user" or self.messages[-1].role == "assistant":
            raise ValueError("invalid agent transcript")
        if sum(len(m.content or "") for m in self.messages) > 48000:
            raise ValueError("transcript too long")
        return self
