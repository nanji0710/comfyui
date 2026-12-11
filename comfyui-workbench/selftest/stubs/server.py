"""最小 PromptServer 桩。"""
from aiohttp import web


class _Instance:
    app = None
    routes = None
    port = 8199


class PromptServer:
    instance = _Instance()
