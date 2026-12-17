import base64, getpass, json, urllib.request

BASE = "https://api.skyportcloud.com"

def call(method, path, token=None, body=None):
    req = urllib.request.Request(BASE + path, method=method,
        data=json.dumps(body).encode() if body else None,
        headers={"Content-Type": "application/json",
                 **({"Authorization": "Bearer " + token} if token else {})})
    try:
        with urllib.request.urlopen(req, timeout=20) as r:
            return r.status, r.read().decode()
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode()

email = input("SkyportHome email: ")
status, text = call("POST", "/users/auth/login",
                    body={"email": email, "password": getpass.getpass()})
if status != 200:
    raise SystemExit(f"login failed: {status} {text}")
token = json.loads(text)["AccessToken"]

# The user ID is inside the token itself; print only the ID, not the token.
claims = json.loads(base64.urlsafe_b64decode(token.split(".")[1] + "=="))
user_id = claims.get("sub") or claims.get("username")
print("user id:", user_id)

# Read-only checks. "owner" is a true/false filter, so try both values.
for path in ["/devices?owner=true", "/devices?owner=false",
             "/devices?owner=true&includeLiveData=true", "/locations"]:
    status, text = call("GET", path, token)
    print(f"\nGET {path} -> {status}\n{text[:1500]}")
