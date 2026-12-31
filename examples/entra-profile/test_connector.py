import secrets
import time
from uuid import uuid4
from unittest.mock import AsyncMock

import jwt
from aiohttp.test_utils import AioHTTPTestCase
from connector import create_app, CONFIG


class ConnectorTest(AioHTTPTestCase):
    async def get_application(self):
        self.key = secrets.token_hex(32)
        self.owner = str(uuid4())
        self.lookup = AsyncMock(return_value=(str(uuid4()), "Fixture"))
        return create_app(self.key, self.lookup)

    async def call(self, tool, handle="-", args=None, **overrides):
        claims = dict(aud=CONFIG["id"], sub=self.owner, tool=tool, version=1,
                      jti=str(uuid4()), exp=int(time.time())+30, account=handle)
        claims.update(overrides)
        token = jwt.encode(claims, self.key, algorithm="HS512")
        return await self.client.post("/entra", headers={"Authorization": "Bearer "+token},
                                      json={"tool": tool, "args": args or {}})

    async def test_isolation_and_revoke(self):
        args = dict(code="fixture", verifier="a"*43, redirectUri=CONFIG["callback"])
        handle = (await (await self.call("connect", args=args)).json())["handle"]
        self.lookup.assert_awaited_once_with(args)
        other = await self.call("profileTool", handle, sub=str(uuid4()))
        self.assertEqual(await other.json(), {"expired": True})
        self.assertEqual(await (await self.call("profileTool", handle)).json(), {"displayName": "Fixture"})
        await self.call("revoke", handle)
        self.assertEqual(await (await self.call("profileTool", handle)).json(), {"expired": True})

    async def test_health_and_token_checks(self):
        nonce = str(uuid4())
        resp = await self.call("health", sub="-", jti=nonce)
        self.assertEqual(await resp.json(), {"version": 1})
        self.assertEqual((await self.call("health", sub="-", jti=nonce)).status, 403)
        self.assertEqual((await self.call("health", sub="-", aud="other")).status, 401)
        self.assertEqual((await self.call("health", sub="-", exp=1)).status, 401)
        self.assertEqual((await self.call("health", sub="-", version=2)).status, 403)
        self.lookup.assert_not_called()
