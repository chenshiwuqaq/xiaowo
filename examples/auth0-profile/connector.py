"""Single-worker Auth0 UserInfo connector for isolated acceptance testing."""
import argparse
import asyncio
import hashlib
import json
import os
import re
import time
from contextlib import suppress
from pathlib import Path
from uuid import UUID, uuid4

import aiohttp
from aiohttp import web
import jwt

CONFIG = json.loads(Path(__file__).with_name("services.example.json").read_text(encoding="utf8"))[0]


def settings():
    domain = os.environ["AUTH0_DOMAIN"].strip().lower()
    client = os.environ["AUTH0_CLIENT_ID"]
    if not re.fullmatch(r"[a-z0-9][a-z0-9-]{0,62}(?:\.[a-z0-9-]+)?\.auth0\.com", domain):
        raise ValueError("Use the default Auth0 tenant domain without scheme or path")
    if not re.fullmatch(r"[a-zA-Z0-9_-]{1,128}", client):
        raise ValueError("Invalid Auth0 client ID")
    return "https://" + domain, client


def registration(destination):
    issuer, client = settings()
    if not re.fullmatch(r"https://[a-zA-Z0-9.-]+(?::[0-9]+)?/auth0", destination):
        raise ValueError("Set the approved HTTPS connector endpoint ending in /auth0")
    return [{**CONFIG, "authorize": issuer+"/authorize", "clientId": client, "destination": destination}]


async def profile(args):
    issuer, client = settings()
    data = dict(client_id=client, client_secret=os.environ["AUTH0_CLIENT_SECRET"],
                code=args["code"], code_verifier=args["verifier"], redirect_uri=CONFIG["callback"],
                grant_type="authorization_code")
    async with aiohttp.ClientSession(cookie_jar=aiohttp.DummyCookieJar()) as session:
        async with session.post(issuer+"/oauth/token", data=data, allow_redirects=False) as response:
            if response.status != 200:
                raise ValueError()
            token = (await response.json())["access_token"]
            if not isinstance(token, str) or not token:
                raise ValueError()
        async with session.get(issuer+"/userinfo", headers={"Authorization": f"Bearer {token}"},
                               allow_redirects=False) as response:
            if response.status != 200:
                raise ValueError()
            subject = (await response.json())["sub"]
            if not isinstance(subject, str) or not 0 < len(subject) <= 255:
                raise ValueError()
            # Only a pseudonym leaves the connector. Never display raw subject or profile fields.
            account = hashlib.sha256((issuer + "\0" + subject).encode()).hexdigest()
            return account, "Auth0 · " + account[:12]


def create_app(key, lookup=profile):
    if len(key.encode("utf8")) != 64:
        raise ValueError("Use a dedicated 64-byte service key")
    seen, sessions = {}, {}

    def purge():
        now = time.time()
        for cache in (seen, sessions):
            for k, entry in list(cache.items()):
                if entry[0] <= now:
                    del cache[k]

    async def sweep():
        while True:
            await asyncio.sleep(5)
            purge()

    async def lifespan(app):
        worker = asyncio.create_task(sweep())
        yield
        worker.cancel()
        with suppress(asyncio.CancelledError):
            await worker
        sessions.clear()

    async def dispatch(request):
        purge()
        auth = request.headers.get("Authorization", "")
        if not auth.startswith("Bearer "):
            raise web.HTTPUnauthorized()
        claims = jwt.decode(auth[7:], key, algorithms=["HS512"], audience=CONFIG["id"],
                            options={"require": ["exp", "sub", "jti", "version", "tool", "account"]})
        tool, owner, handle = claims["tool"], claims["sub"], claims["account"]
        jti = str(UUID(claims["jti"]))
        body = await request.json()
        if (claims["version"] != 1 or claims["exp"] > time.time() + 35 or jti in seen
                or body["tool"] != tool or claims["aud"] != CONFIG["id"]):
            raise web.HTTPForbidden()
        seen[jti] = (claims["exp"],)
        args = body["args"]
        if tool == "health" and owner == handle == "-" and args == {}:
            return {"version": 1}
        owner = str(UUID(owner))
        if tool == "connect" and handle == "-":
            if (len(sessions) >= 512 or args["redirectUri"] != CONFIG["callback"]
                    or not re.fullmatch(r"[A-Za-z0-9_-]{43}", args["verifier"])
                    or not 1 <= len(args["code"]) <= 4096):
                raise web.HTTPBadRequest()
            account, name = await asyncio.wait_for(lookup(args), 12)
            handle = str(uuid4())
            sessions[handle] = (time.time() + 590, owner, name)
            return {"account": account, "handle": handle}
        if args != {} or tool not in ("profileTool", "revoke"):
            raise web.HTTPBadRequest()
        entry = sessions.get(handle)
        if not entry or entry[1] != owner:
            return {"expired": True}
        if tool == "revoke":
            del sessions[handle]
            return {}
        return {"displayName": entry[2]}

    async def endpoint(request):
        try:
            result = await dispatch(request)
        except web.HTTPException:
            raise
        except jwt.InvalidTokenError:
            raise web.HTTPUnauthorized() from None
        except (ValueError, KeyError, TypeError, AttributeError, aiohttp.ClientError, asyncio.TimeoutError):
            raise web.HTTPBadRequest() from None
        return web.json_response(result, headers={"Cache-Control": "no-store"})

    app = web.Application(client_max_size=32768)
    app.cleanup_ctx.append(lifespan)
    app.router.add_post("/auth0", endpoint)
    return app


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--registration", metavar="HTTPS_URL", help="Print public service registration and exit")
    options = parser.parse_args()
    if options.registration:
        print(json.dumps(registration(options.registration), ensure_ascii=False))
    else:
        settings()
        if not os.environ["AUTH0_CLIENT_SECRET"]:
            raise ValueError("Missing Auth0 application credential")
        web.run_app(create_app(os.environ[CONFIG["keyEnv"]]), host="127.0.0.1", port=9156, access_log=None)
