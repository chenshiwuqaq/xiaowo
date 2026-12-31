//! The webview never chooses a URL or receives a bearer token.
use crate::*;
use reqwest::{
    blocking::{Client, RequestBuilder, Response},
    redirect::Policy,
};
use std::{io::Read, time::Duration};
const PRODUCTION: &str = "https://47.121.202.205/api";
fn origin() -> &'static str {
    #[cfg(test)]
    if let Some(url) = super::acceptance::TEST_API.get() {
        return &url.0;
    }
    PRODUCTION
}
pub const EXPIRED: &str = "登录已过期，请重新验证。本机文稿已保留";
const UNAVAILABLE: &str = "无法连接栖迟 HTTPS 服务，请检查网络、系统时间和证书";
const MAX: u64 = 96 * 1024 * 1024;
#[derive(Serialize, Deserialize, Clone)]
pub struct Credentials {
    pub user: i64,
    pub name: String,
    pub token: String,
}
#[derive(Clone)]
pub struct Cloud {
    pub auth: Credentials,
    pub http: Client,
    #[cfg(test)]
    pub fixture: Option<Arc<dyn Fn(reqwest::blocking::Request) -> Result<Value> + Send + Sync>>,
}
fn client() -> Result<Client> {
    let builder = Client::builder();
    #[cfg(test)]
    let builder = match super::acceptance::TEST_API.get() {
        Some((_, cert)) => builder.add_root_certificate(reqwest::Certificate::from_der(cert)?),
        None => builder,
    };
    Ok(builder
        .https_only(true)
        .redirect(Policy::none())
        .no_proxy()
        .connect_timeout(Duration::from_secs(9))
        .timeout(Duration::from_secs(30))
        .retry(reqwest::retry::never())
        .build()
        .map_err(|_| UNAVAILABLE)?)
}
pub fn number(v: &Value) -> Result<i64> {
    v.as_i64()
        .or_else(|| v.as_str()?.parse().ok())
        .filter(|n| *n >= 0)
        .ok_or_else(|| "云端编号异常".into())
}
pub fn string(v: &Value) -> Result<&str> {
    v.as_str().ok_or_else(|| "云端响应不完整".into())
}
pub fn items(v: &Value) -> Result<&Vec<Value>> {
    v.as_array().ok_or_else(|| "云端清单异常".into())
}
pub fn bytes(resp: Response, max: u64) -> Result<Vec<u8>> {
    let mut data = vec![];
    resp.take(max + 1)
        .read_to_end(&mut data)
        .map_err(|_| UNAVAILABLE)?;
    if data.len() as u64 > max {
        return Err("云端记录过大".into());
    }
    Ok(data)
}
fn decode(req: RequestBuilder, probe: bool) -> Result<Value> {
    let resp = req.send().map_err(|_| UNAVAILABLE)?;
    let status = resp.status().as_u16();
    if status == 401 {
        return Err(EXPIRED.into());
    }
    if probe && status == 404 {
        return Ok(Value::Null);
    }
    if status != 200 {
        return Err(format!("服务响应异常（HTTP {status}）").into());
    }
    let mut data: Value =
        serde_json::from_slice(&bytes(resp, MAX)?).map_err(|_| "服务返回的内容无法解析")?;
    match data["code"].as_i64() {
        Some(200) => Ok(data["data"].take()),
        Some(401) => Err(EXPIRED.into()),
        Some(403) => Err("当前账号没有操作权限".into()),
        Some(404) if probe => Ok(Value::Null),
        Some(1001) => Err("账号或密码不正确".into()),
        Some(1002) => Err("账号已存在（1002）".into()),
        Some(1003) => Err("密保答案不正确（1003）".into()),
        Some(1004) => Err("当前密码不正确（1004）".into()),
        Some(1006) => Err("尝试次数过多，请稍后再试（1006）".into()),
        Some(4092) => Err("账号设置已变化，请重新加载后核对".into()),
        Some(4091) => Err("网页端已更新，请先同步并比较版本（4091）".into()),
        Some(n) => Err(format!("云端未接受请求（{n}）").into()),
        _ => Err("无法识别服务响应".into()),
    }
}
pub fn profile_media(api: &Cloud, q: &Value) -> Result<Value> {
    use base64::{engine::general_purpose::STANDARD, Engine};
    let path = string(&q["path"])?;
    if !regex::Regex::new(
        r"^/upload/(avatar|image)/[0-9-]{6,10}/[a-f0-9-]{36}\.(png|jpeg|jpg|gif|webp)$",
    )?
    .is_match(path)
    {
        return Err("图片地址无效".into());
    }
    let profile = api.get("/user/profile")?;
    if number(&profile["id"])? != api.auth.user
        || (profile["avatar"] != path && profile["noteBg"] != path)
    {
        return Err("图片未关联本账号".into());
    }
    let origin = origin().strip_suffix("/api").ok_or("服务地址无效")?;
    let resp = api
        .http
        .get(format!("{origin}{path}"))
        .send()
        .map_err(|_| UNAVAILABLE)?;
    if !resp.status().is_success() {
        return Err("图片暂不可用".into());
    }
    let mime = match path.rsplit('.').next() {
        Some("png") => "png",
        Some("gif") => "gif",
        Some("webp") => "webp",
        _ => "jpeg",
    };
    Ok(json!(format!(
        "data:image/{mime};base64,{}",
        STANDARD.encode(bytes(resp, 10 * 1024 * 1024)?)
    )))
}

pub fn account_action(op: &str, q: &Value) -> Result<Value> {
    if op == "check-account" {
        let mut url = reqwest::Url::parse(&format!("{}/auth/check-account", origin()))?;
        url.query_pairs_mut()
            .append_pair("account", string(&q["account"])?);
        let result = decode(client()?.get(url), false)?;
        return Ok(json!(result.as_bool().ok_or("账号检查失败")?));
    }
    let path = match op {
        "register" => "/auth/recovery/register",
        "recovery/reset" => "/auth/recovery/reset",
        "recovery/question" => {
            let reply = decode(
                client()?
                    .post(format!("{}/auth/recovery/question", origin()))
                    .json(q),
                false,
            )?;
            return Ok(json!(reply.as_str().ok_or("密保问题无法读取")?));
        }
        _ => return Err("不支持的账号操作".into()),
    };
    // Registration may return credentials. Never forward them to the renderer.
    decode(client()?.post(format!("{}{path}", origin())).json(q), false)?;
    Ok(Value::Null)
}
impl Cloud {
    pub fn restore(auth: Credentials) -> Result<Self> {
        Ok(Self {
            auth,
            http: client()?,
            #[cfg(test)]
            fixture: None,
        })
    }
    pub fn login(q: &Value) -> Result<Self> {
        let account = string(&q["username"])?.trim();
        let password = string(&q["password"])?;
        if account.is_empty() || password.is_empty() {
            return Err("请输入账号和密码".into());
        }
        let http = client()?;
        let data = decode(
            http.post(format!("{}/auth/login", origin()))
                .json(&json!({"account":account,"password":password})),
            false,
        )?;
        let user = number(&data["user"]["id"])?;
        let token = string(&data["token"])?.to_owned();
        if user <= 0 || token.is_empty() {
            return Err("登录响应无效".into());
        }
        let name = string(&data["user"]["username"])?.to_owned();
        Ok(Self {
            auth: Credentials { user, name, token },
            http,
            #[cfg(test)]
            fixture: None,
        })
    }
    pub fn get(&self, path: &str) -> Result<Value> {
        #[cfg(test)]
        if self.fixture.is_some() {
            return self.send(self.request("GET", path)?);
        }
        decode(self.request("GET", path)?, false)
    }
    pub fn request(&self, method: &str, path: &str) -> Result<RequestBuilder> {
        if !path.starts_with('/') || path.contains("..") || path.contains("://") {
            return Err("接口地址无效".into());
        }
        Ok(self
            .http
            .request(method.parse()?, format!("{}{path}", origin()))
            .bearer_auth(&self.auth.token))
    }
    pub fn send(&self, req: RequestBuilder) -> Result<Value> {
        #[cfg(test)]
        if let Some(fixture) = &self.fixture {
            return fixture(req.build()?);
        }
        decode(req, false)
    }
    pub fn probe(&self) -> Result<Value> {
        #[cfg(test)]
        if self.fixture.is_some() {
            return self.get("/sync/v1/bootstrap?includeTrash=true");
        }
        decode(
            self.request("GET", "/sync/v1/bootstrap?includeTrash=true")?,
            true,
        )
    }
}

#[cfg(test)]
pub mod integration {
    use super::*;
    // Opt in explicitly. A random isolated account is reused via Windows DPAPI, never printed.
    pub fn account() -> Result<Value> {
        let home = PathBuf::from(std::env::var_os("XW_TEST_HOME").ok_or("需要隔离联调目录")?);
        std::fs::create_dir_all(&home)?;
        let path = home.join("account.dpapi");
        if path.try_exists()? {
            return Ok(serde_json::from_slice(&vault::protect(
                &std::fs::read(path)?,
                false,
            )?)?);
        }
        let name = format!("xw_win_{}", &uuid().replace('-', "")[..11]);
        let password = uuid().replace('-', "");
        let input = json!({"username":name,"password":password});
        let request = json!({"account":name,"username":"Windows 联调","question":"我的独立短语是什么？","answer":uuid(),"password":password,"email":format!("{name}@example.invalid")});
        decode(
            client()?
                .post(format!("{}/auth/register", PRODUCTION))
                .json(&request),
            false,
        )?;
        vault::atomic(&path, &vault::protect(&serde_json::to_vec(&input)?, true)?)?;
        Ok(input)
    }
    #[test]
    #[ignore = "requires authorized live test account"]
    fn existing_account_capability() -> Result<()> {
        let home = PathBuf::from(std::env::var_os("XW_TEST_HOME").ok_or("需已有联调目录")?);
        let raw = std::fs::read(home.join("account.dpapi"))?;
        let cloud = Cloud::login(&serde_json::from_slice(&vault::protect(&raw, false)?)?)?;
        let boot = cloud.probe()?;
        if boot.is_null() {
            println!("legacy service");
        } else {
            assert_eq!(number(&boot["userId"])?, cloud.auth.user);
            println!(
                "protocol {} writable {}",
                boot["protocol"], boot["writable"]
            );
        }
        Ok(())
    }
    #[test]
    #[ignore = "requires authorized live test account"]
    fn live_https_protocol() -> Result<()> {
        let cloud = Cloud::login(&account()?)?;
        let profile = cloud.get("/user/profile")?;
        assert_eq!(number(&profile["id"])?, cloud.auth.user);
        println!("HTTPS login + profile OK");
        println!(
            "sync protocol probe: {:?}",
            cloud.probe().map(|v| v["protocol"].clone())
        );
        let list = cloud.get("/note/list")?;
        let rows = items(&list)?;
        println!(
            "notes {} folders {} types {}",
            rows.len(),
            items(&cloud.get("/folder/tree")?)?.len(),
            items(&profile["noteTypes"]["items"])?.len()
        );
        if rows.is_empty() {
            for title in ["Windows 联调 · 春日实验记录", "Windows 联调 · 明日清单"]
            {
                let d = json!({"title":title,"content":"室温 20 ℃，湿度 40%。\n\n## 实验记录\n\n薄荷新长出两片叶子。\n","noteType":1,"folderId":0,"tagNames":["联调"]});
                cloud.send(cloud.request("POST", "/note")?.json(&d))?;
            }
        }
        let list = cloud.get("/note/list")?;
        assert!(items(&list)?.len() >= 2);
        let id = number(&list[0]["id"])?;
        let detail = cloud.get(&format!("/note/{id}"))?;
        assert!(detail["content"].is_string());
        println!(
            "HTTPS notes OK, revision available {}",
            detail["revision"].is_string()
        );
        Ok(())
    }
}
