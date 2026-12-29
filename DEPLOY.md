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

Jenkins 每两分钟在后台检查一次本机 `E:\deskTop\xiaowo` 的 `origin/master` 最新 Git 记录。空闲检查会出现在 Jenkins 历史里，但不会启动 Python、连接 GitHub 或部署。只有 Git 成功推送并在该记录写入 `update by push`、提交号与上次处理的不同，才会静默启动发布程序。程序会核对 GitHub master，提交号一致才会继续。

请使用本仓库的 Git 命令行推送。提交、拉取、推送其他分支、其他电脑推送、推送时显示 `Everything up-to-date` 都不会触发部署。连续推送只处理检查时最新的一条记录。如果期间拉取了其他人的新提交，旧推送会被跳过。安装时以当前记录为起点，电脑需登录配置任务的 Windows 账户。

## 看结果

打开 [Jenkins 任务](http://127.0.0.1:9090/job/xiaowo-github-master/)，进入最近一次构建的「控制台输出」。

- `VERIFIED` 表示该提交已发布并通过公网检查。核对同一行的完整提交号。检查包括证书信任与 IP、首页、版本、数据库接口、HTTP 308 跳转和 ACME 路径。
- `No new local master push` 或 `No local master push` 表示没有待发布的本机推送。`No changes` 表示版本已上线。
- 每次新推送只尝试一次。失败时查看 `%USERPROFILE%\AppData\Local\XiaowoCI\last.log`，修复后推送新的提交。「立即构建」也会检查推送记录。要暂停自动发布，禁用这个 Jenkins 任务。

打开 [小窝](https://47.121.202.205/) 查看页面，或在 [线上版本](https://47.121.202.205/revision.txt) 核对提交号。首次自动发布成功后才有版本文件。

## 故障和回退

构建或传输失败不会切换版本。服务重启期间会短暂中断。服务器通过本机 443 校验公网证书、首页、版本文件和数据库接口。失败时尝试切回上一个版本并重新验证，成功时记录 `RESTORED HTTPS`。仅外网验证失败时保留服务器已通过检查的版本，下次重新验证。要撤销已上线的改动，执行 `git revert 提交号`，再推送 master。

只自动更新网页和后端程序。数据库变更、服务器配置和部署工具升级须单独处理。密钥保存在本机用户目录，勿上传。只有可信维护者才能向 master 合并代码，构建和测试会以本机登录用户身份运行。HTTPS 证书与续签独立于发布目录。安装及迁移步骤见 [部署说明](deploy/README.md)。

本地开发启动后端需要设置 MYNOTE_DB_PASSWORD、MYNOTE_JWT_SECRET 和 MYNOTE_AES_KEY，沿用自己已有的开发环境值。
