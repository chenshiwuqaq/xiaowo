# 小窝自动发布

## 平时怎么更新

在 Windows 上登录配置发布任务的账户，确保 Jenkins 正在运行。在项目目录检查改动，只提交准备上线的文件。在 master 分支执行：

```powershell
git status
git add -- MyNote/src Mynote_UI/src
git diff --cached --stat
git commit -m "更新小窝"
git push origin master
```

依赖、配置或其他目录有修改时，单独把对应文件加入提交。请勿提交本地密钥、上传目录、构建目录或真实用户数据。

Jenkins 每两分钟检查一次 GitHub 的 master。只发布最新提交。电脑关机、睡眠或退出 Windows 登录时无法执行，恢复登录后会再次检查。服务器上的旧版本在此期间仍可使用。

## 看结果

打开 [Jenkins 任务](http://127.0.0.1:9090/job/xiaowo-github-master/)，进入最近一次构建的「控制台输出」。

- `VERIFIED` 表示该提交已发布并通过公网检查。
- `No changes` 表示没有新提交。
- 构建失败时，查看 `%USERPROFILE%\AppData\Local\XiaowoCI\last.log`。可点击「立即构建」重试。要暂停自动发布，禁用这个 Jenkins 任务。

打开 [小窝](http://47.121.202.205/) 查看页面，或在 [线上版本](http://47.121.202.205/revision.txt) 核对提交号。首次自动发布成功后才有版本文件。

## 故障和回退

构建或传输失败不会切换版本。服务重启期间会短暂中断。服务器检查首页或数据库接口失败时尝试切回上一个版本。仅外网验证失败时保留服务器已通过检查的版本，下次重新验证。要撤销已上线的改动，执行 `git revert 提交号`，再推送 master。

只自动更新网页和后端程序。数据库变更、服务器配置和部署工具升级须单独处理。密钥保存在本机用户目录，勿上传。只有可信维护者才能向 master 合并代码，构建和测试会以本机登录用户身份运行。公网目前使用 HTTP，请勿输入真实密钥或敏感笔记。

本地开发启动后端需要设置 MYNOTE_DB_PASSWORD、MYNOTE_JWT_SECRET 和 MYNOTE_AES_KEY，沿用自己已有的开发环境值。
