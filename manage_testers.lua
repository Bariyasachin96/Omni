require 'import'
import 'android.widget.LinearLayout'
import 'android.widget.TextView'
import 'android.widget.EditText'
import 'android.widget.Button'
import 'android.view.ViewGroup$LayoutParams'

local SA_EMAIL = "firebase-adminsdk-fbsvc@easy-voice-e53f0.iam.gserviceaccount.com"
-- The Firebase service-account private key is NOT stored in this file any more.
-- Set EV_FIREBASE_SA_KEY to the PEM text before running (literal newlines or
-- \n escapes both work); everything below uses it exactly as before.
local SA_KEY = os.getenv("EV_FIREBASE_SA_KEY")
if SA_KEY then SA_KEY = SA_KEY:gsub("\\n", "\n") end
assert(SA_KEY and #SA_KEY > 0, "EV_FIREBASE_SA_KEY is not set")
local DB_URL = "https://easy-voice-e53f0-default-rtdb.firebaseio.com"

local function b64url(bytes)
    local B = luajava.bindClass("android.util.Base64")
    return tostring(B.encodeToString(bytes, 11))
end

local function b64url_str(s)
    return b64url(luajava.newInstance("java.lang.String", s):getBytes("UTF-8"))
end

local function loadKey(pem)
    local keyStr = pem:gsub("%-%-%-%-%-[^\n]+%-%-%-%-%-",""):gsub("%s","")
    local B      = luajava.bindClass("android.util.Base64")
    local bytes  = B.decode(keyStr, 0)
    local KF     = luajava.bindClass("java.security.KeyFactory")
    local Spec   = luajava.bindClass("java.security.spec.PKCS8EncodedKeySpec")
    return KF.getInstance("RSA"):generatePrivate(Spec(bytes))
end

local function rs256(data, key)
    local Sig = luajava.bindClass("java.security.Signature")
    local sig = Sig.getInstance("SHA256withRSA")
    sig:initSign(key)
    sig:update(luajava.newInstance("java.lang.String", data):getBytes("UTF-8"))
    return sig:sign()
end

local function getToken()
    local t   = math.floor(os.time())
    local hdr = b64url_str('{"alg":"RS256","typ":"JWT"}')
    local pay = b64url_str(string.format(
        '{"iss":"%s","scope":"https://www.googleapis.com/auth/firebase","aud":"https://oauth2.googleapis.com/token","iat":%d,"exp":%d}',
        SA_EMAIL, t, t+3600))
    local unsigned = hdr.."."..pay
    local jwt      = unsigned.."."..b64url(rs256(unsigned, loadKey(SA_KEY)))
    local body     = "grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Ajwt-bearer&assertion="..jwt

    local URL  = luajava.bindClass("java.net.URL")
    local conn = URL("https://oauth2.googleapis.com/token"):openConnection()
    conn:setRequestMethod("POST")
    conn:setDoOutput(true)
    conn:setRequestProperty("Content-Type","application/x-www-form-urlencoded")
    local os = conn:getOutputStream()
    os:write(luajava.newInstance("java.lang.String", body):getBytes("UTF-8"))
    os:close()

    local code   = conn:getResponseCode()
    local stream = code == 200 and conn:getInputStream() or conn:getErrorStream()
    local reader = luajava.newInstance("java.io.BufferedReader",
                     luajava.newInstance("java.io.InputStreamReader", stream))
    local resp, line = "", reader:readLine()
    while line do resp = resp..tostring(line); line = reader:readLine() end
    return resp:match('"access_token"%s*:%s*"([^"]+)"')
end

local function fbRequest(method, email, token)
    local key  = email:match("^%s*(.-)%s*$"):gsub("%.", ",")
    local url  = DB_URL.."/testers/"..key..".json?access_token="..token
    local body = method == "PUT" and '{"active":true}' or nil

    local URL  = luajava.bindClass("java.net.URL")
    local conn = URL(url):openConnection()
    conn:setRequestMethod(method)
    conn:setConnectTimeout(10000)
    conn:setReadTimeout(10000)
    if body then
        conn:setDoOutput(true)
        conn:setRequestProperty("Content-Type","application/json")
        local os = conn:getOutputStream()
        os:write(luajava.newInstance("java.lang.String", body):getBytes("UTF-8"))
        os:close()
    end
    return conn:getResponseCode()
end

local function runBg(fn)
    luajava.newInstance("java.lang.Thread",
        luajava.createProxy("java.lang.Runnable",{run=fn})):start()
end

-- UI
local root = LinearLayout(activity)
root:setOrientation(1)
root:setPadding(40,60,40,40)

local lbl = TextView(activity)
lbl:setText("Easy Voice - Tester Manager")
lbl:setTextSize(20)
root:addView(lbl)

local emailField = EditText(activity)
emailField:setHint("Email: name@gmail.com")
root:addView(emailField)

local addBtn = Button(activity)
addBtn:setText("  Add Tester  ")
root:addView(addBtn)

local removeBtn = Button(activity)
removeBtn:setText("  Remove Tester  ")
root:addView(removeBtn)

local statusView = TextView(activity)
statusView:setText("")
statusView:setTextSize(15)
root:addView(statusView)

local function setStatus(msg)
    activity:runOnUiThread(function() statusView:setText(msg) end)
end

local function doAction(method)
    local email = emailField:getText():toString()
    if email == "" then setStatus("Email daalo!"); return end
    setStatus("Please wait...")
    runBg(function()
        local ok, token = pcall(getToken)
        if not ok or not token then
            setStatus("Token error — internet check karo")
            return
        end
        local ok2, code = pcall(fbRequest, method, email, token)
        if ok2 and code == 200 then
            local act = method == "PUT" and "ADDED" or "REMOVED"
            setStatus(act..": "..email:match("^%s*(.-)%s*$"))
        else
            setStatus("Error code: "..tostring(ok2 and code or code))
        end
    end)
end

addBtn:onClick(function() doAction("PUT") end)
removeBtn:onClick(function() doAction("DELETE") end)

activity:setContentView(root)
