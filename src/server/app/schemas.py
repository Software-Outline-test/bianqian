"""Strict public contract; never include user text in validation responses."""
from typing import Literal
import re
from pydantic import BaseModel, ConfigDict, Field, field_validator, model_validator

Tag = Literal["STUDY", "WORK", "LIFE", "MEETING", "TODO", "IDEA", "REFERENCE", "IMPORTANT"]
MODEL_ID_PATTERN = r"^[A-Za-z0-9][A-Za-z0-9._:/-]{0,199}$"


def is_model_id(value) -> bool:
    return isinstance(value, str) and re.fullmatch(MODEL_ID_PATTERN, value) is not None


class StrictModel(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)


class Source(StrictModel):
    title: str = Field(max_length=120)
    body: str = Field(min_length=1, max_length=12000)
    mode: Literal["text", "checklist"]

    @field_validator("title")
    @classmethod
    def title_limit(cls, value: str) -> str:
        if len(value.encode("utf-16-le")) // 2 > 120:
            raise ValueError("title too long")
        return value

    @field_validator("body")
    @classmethod
    def nonblank(cls, value: str) -> str:
        if not value.strip():
            raise ValueError("empty source")
        return value


class TransformRequest(StrictModel):
    request_id: str = Field(pattern=r"^[A-Za-z0-9-]{16,64}$")
    operation: Literal["organize", "summarize", "format_note", "extract_tasks"]
    format: Literal["general", "course", "meeting", "steps"]
    locale: Literal["zh-CN", "zh-TW", "en"]
    source: Source
    model: str | None = Field(default=None, pattern=MODEL_ID_PATTERN, max_length=200)


class Task(StrictModel):
    text: str = Field(min_length=1, max_length=1000)
    owner: str | None = Field(max_length=120)
    due_text: str | None = Field(max_length=120)
    source_quote: str = Field(min_length=1, max_length=4000)


class ModelResult(StrictModel):
    title: str = Field(max_length=120)
    body: str = Field(max_length=30000)
    summary: str = Field(max_length=6000)
    suggested_tags: list[Tag] = Field(max_length=8)
    tasks: list[Task] = Field(max_length=30)
    warnings: list[str] = Field(max_length=10)

    @model_validator(mode="after")
    def validate_values(self):
        if len(self.title.encode("utf-16-le")) // 2 > 120:
            raise ValueError("title too long")
        if len(set(self.suggested_tags)) != len(self.suggested_tags):
            raise ValueError("duplicate tags")
        if any(len(item) > 1000 for item in self.warnings):
            raise ValueError("warning too long")
        return self


class TransformResponse(ModelResult):
    request_id: str
    schema_version: Literal[1] = 1


def validate_result(result: ModelResult, request: TransformRequest) -> None:
    if request.operation in ("organize", "format_note") and not result.body.strip():
        raise ValueError("missing body")
    if request.operation == "summarize" and not result.summary.strip():
        raise ValueError("missing summary")
    if request.operation != "extract_tasks" and result.tasks:
        raise ValueError("unexpected tasks")
    if request.operation == "extract_tasks" and result.body:
        raise ValueError("task output must use task array")
    for task in result.tasks:
        if not task.text.strip() or not task.source_quote.strip():
            raise ValueError("empty task")
        if task.source_quote not in request.source.body:
            raise ValueError("ungrounded quote")
        for detail in (task.owner, task.due_text):
            if detail is not None and (not detail.strip() or detail not in task.source_quote):
                raise ValueError("ungrounded task detail")
