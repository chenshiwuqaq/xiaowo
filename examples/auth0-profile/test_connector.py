import os
import unittest
import secrets
import time
from uuid import uuid4
from unittest.mock import AsyncMock, MagicMock, patch

import jwt
from aiohttp.test_utils import AioHTTPTestCase
from connector import create_app, CONFIG, profile, registration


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
        return await self.client.post("/auth0", headers={"Authorization": "Bearer "+token},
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


@patch.dict(os.environ, AUTH0_DOMAIN="demo.us.auth0.com", AUTH0_CLIENT_ID="client",
            AUTH0_CLIENT_SECRET="test-only-secret")
class ProviderTest(unittest.IsolatedAsyncioTestCase):
    def test_public_registration(self):
        services = registration("https://connector.example.invalid/auth0")
        self.assertEqual(services[0]["authorize"], "https://demo.us.auth0.com/authorize")
        self.assertEqual(services[0]["scope"], "openid")
        self.assertNotIn("test-only-secret", str(services))

    def test_reject_unregistered_host_and_redirects(self):
        for host in ("tenant.auth0.com.invalid", "example.invalid", "tenant.auth0.com/path", "user@tenant.auth0.com"):
            with self.subTest(host=host), patch.dict(os.environ, AUTH0_DOMAIN=host):
                with self.assertRaises(ValueError):
                    registration("https://connector.example.invalid/auth0")

    @patch("connector.aiohttp.ClientSession")
    async def test_exchange_and_userinfo(self, make_session):
        session = MagicMock()
        make_session.return_value.__aenter__.return_value = session
        token = session.post.return_value.__aenter__.return_value
        token.status = 200
        token.json = AsyncMock(return_value={"access_token": "fixture-token"})
        user = session.get.return_value.__aenter__.return_value
        user.status = 200
        user.json = AsyncMock(return_value={"sub": "auth0|first", "email": "ignored@example.invalid"})
        args = {"code": "fixture-code", "verifier": "v"*43}
        first = await profile(args)
        self.assertEqual(first, await profile(args))
        self.assertNotIn("auth0|first", str(first))
        self.assertNotIn("ignored", str(first))
        session.post.assert_called_with("https://demo.us.auth0.com/oauth/token", allow_redirects=False,
                data=dict(client_id="client", client_secret="test-only-secret", grant_type="authorization_code",
                          code="fixture-code", code_verifier="v"*43, redirect_uri=CONFIG["callback"]))
        session.get.assert_called_with("https://demo.us.auth0.com/userinfo", allow_redirects=False,
                                       headers={"Authorization": "Bearer fixture-token"})
        user.json.return_value = {"sub": "auth0|second"}
        self.assertNotEqual(first[1], (await profile(args))[1])
        token.status = 302
        with self.assertRaises(ValueError):
            await profile(args)
