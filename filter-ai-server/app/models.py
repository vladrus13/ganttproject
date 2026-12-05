"""Request/response schemas."""
from typing import Annotated, Literal

from pydantic import BaseModel, Field, StringConstraints

Query = Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=2000)]


class Column(BaseModel):
    name: str = Field(min_length=1)
    type: str = Field(min_length=1)
    title: str | None = None


class GenerateRequest(BaseModel):
    query: Query
    dialect: Literal["h2"]
    table: str = Field(min_length=1)
    columns: list[Column] = Field(min_length=1, max_length=500)
    locale: str | None = None


class GenerateResponse(BaseModel):
    where: str
