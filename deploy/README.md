# 本地部署与恢复

适用范围：单用户本机或受控开发环境。当前没有完整身份认证与知识空间隔离；Compose发布的端口只绑定127.0.0.1。不要直接改成公网发布来代替身份与权限实现。

2026-11-26已核对配置，尚未在Docker环境启动或恢复。下面是可执行的操作入口，不是已完成演练的记录。

## 启动

在仓库根目录，用已有 `.env` 或从 `.env.example` 准备配置。设置数据库密码、模型凭据和Provider加密密钥；后续恢复必须使用原Provider加密密钥，否则无法解密已保存的模型凭据。

```shell
docker compose config --quiet
docker compose up -d --build
docker compose ps -a
python evaluation/run_deploy_smoke.py
```

前端地址 `http://127.0.0.1:5173/`；后端健康地址 `http://127.0.0.1:18080/actuator/health`。

启动依赖：MySQL与Redis健康；`qdrant-init`在自己的curl镜像中有限重试等待Qdrant健康，再检查/创建collection；初始化成功后启动storage后端；后端健康后启动Nginx前端。默认Qdrant镜像不依赖额外安装wget。

`run_deploy_smoke.py`只检查只读HTTP入口、前端及反代；42份SQL的编号检查是本地文件检查，不证明目标库迁移已完成，也不验证模型质量。完整演示另需本人完成上传、问答、面试与复习，不能用只读smoke代替。

## 四种持久数据

| Compose卷 | 容器挂载 | 保存内容 | 恢复注意事项 |
| --- | --- | --- | --- |
| `mysql-data` | mysql的`/var/lib/mysql` | 文档版本/发布指针、任务、简历、会话、评分、复习、Provider与实验事实 | 物理恢复使用相同MySQL镜像版本；旧卷不会重新执行初始化SQL |
| `qdrant-data` | qdrant的`/qdrant/storage` | Dense向量与元数据 | 与业务库的source/version/generation保持同一备份时点 |
| `app-data` | backend的`/app/.tmp` | `file-objects/`原文件、`sparse-index/`Lucene索引 | 不能只备份数据库或只保存向量 |
| `redis-data` | redis的`/data` | Redis AOF/回答缓存 | 是派生缓存，不是会话和回答的事实源；模型/资料变化后不能把旧缓存当最新结果 |

2026-11-26新增 `app-data`。对已经运行过的旧容器，先备份并迁出其 `/app/.tmp`，再重建容器并将原数据导入新卷；不要直接覆盖非空新卷。空新卷不会自动找回旧容器可写层中的文件。

42份SQL仅在MySQL首次创建空数据目录时自动执行。已有数据库升级必须核对实际表/列/索引和已执行记录，备份后仅执行缺失的兼容迁移，不能重跑 `001–042` 代替版本判断。

## 停写备份

这里采用完整停机后备份卷的简单方案，避免同时复制仍在变更的MySQL、Qdrant与Lucene文件。执行前确认当前Compose项目就是要备份的环境；备份目录必须放在仓库之外或被忽略目录。

1. 停止应用及所有数据服务：`docker compose stop`。确认所有相关容器均为停止状态。
2. 用以下Python脚本备份实际挂载卷，记录各容器镜像ID及归档Hash。脚本不改写业务数据、不整体解压重压已有归档。
3. 确认四个归档与manifest保存成功后，再执行 `docker compose up -d` 恢复原环境。

在项目根目录运行下面的Python代码；修改 `backup` 为本次唯一的新目录。需要Docker可以拉取或已缓存 `alpine:3.20`。

```python
from pathlib import Path
import hashlib
import json
import subprocess

backup = Path(".tmp/backup-20261126")
backup.mkdir(parents=True, exist_ok=False)
mounts = {"mysql": "/var/lib/mysql", "qdrant": "/qdrant/storage",
          "backend": "/app/.tmp", "redis": "/data"}
manifest = {}
for service, mount in mounts.items():
    cid = subprocess.check_output(
        ["docker", "compose", "ps", "-a", "-q", service], text=True).strip()
    if not cid or "\n" in cid:
        raise RuntimeError(f"{service}: 需要唯一的现有容器")
    info = json.loads(subprocess.check_output(["docker", "inspect", cid]))[0]
    if info["State"]["Running"] or info["State"].get("Restarting"):
        raise RuntimeError(f"{service}: 需要先停止容器")
    if not any(m["Type"] == "volume" and m["Destination"] == mount for m in info["Mounts"]):
        raise RuntimeError(f"{service}: 挂载结构不匹配，先核对旧版本数据位置")
    archive = backup / f"{service}.tar"
    with archive.open("xb") as output:
        subprocess.run(["docker", "run", "--rm", "--volumes-from", f"{cid}:ro",
                        "alpine:3.20", "tar", "-C", mount, "-cf", "-", "."],
                       stdout=output, check=True)
    with archive.open("rb") as content:
        digest = hashlib.file_digest(content, "sha256").hexdigest()
    manifest[service] = {"mount": mount, "imageId": info["Image"],
                         "image": info["Config"]["Image"], "sha256": digest}
(backup / "manifest.json").write_text(
    json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")
# 保存当时使用的镜像与标签，恢复时不重新构建一个不同的镜像。
subprocess.run(["docker", "image", "save", "--output", str(backup / "images.tar"),
                *dict.fromkeys(item["image"] for item in manifest.values())], check=True)
```

备份目录包含真实资料与业务数据，不提交Git。另行安全保管Provider加密密钥和必要环境配置，不把密钥写入manifest。

## 在隔离环境恢复

在另一台隔离机器或空测试环境恢复，保留原环境和原归档。先使用manifest记录的相同镜像版本及原配置准备环境；存在业务数据时不执行下面的恢复。不要用 `docker compose down -v` 清理原环境。

先加载备份时的镜像并只创建容器，不启动服务。保持原Compose项目名称，使后端镜像标签对应；不要在恢复前重新build替换原标签：

```shell
docker image load --input .tmp/backup-20261126/images.tar
docker compose create --no-build mysql qdrant redis backend
```

将备份放在新环境 `.tmp/backup-20261126`，然后运行：

```python
from pathlib import Path
import hashlib
import json
import subprocess

backup = Path(".tmp/backup-20261126")
manifest = json.loads((backup / "manifest.json").read_text(encoding="utf-8"))
mounts = {"mysql": "/var/lib/mysql", "qdrant": "/qdrant/storage",
          "backend": "/app/.tmp", "redis": "/data"}
targets = {}
# 先核对全部归档、镜像和空卷，再开始任何写入。
for service, mount in mounts.items():
    item = manifest[service]
    if item["mount"] != mount:
        raise RuntimeError(f"{service}: 备份挂载约定不匹配")
    archive = backup / f"{service}.tar"
    with archive.open("rb") as content:
        if hashlib.file_digest(content, "sha256").hexdigest() != item["sha256"]:
            raise RuntimeError(f"{service}: 归档不完整")
    cid = subprocess.check_output(
        ["docker", "compose", "ps", "-a", "-q", service], text=True).strip()
    if not cid or "\n" in cid:
        raise RuntimeError(f"{service}: 需要唯一恢复容器")
    info = json.loads(subprocess.check_output(["docker", "inspect", cid]))[0]
    if info["State"]["Running"] or info["State"].get("Restarting") or info["Image"] != item["imageId"]:
        raise RuntimeError(f"{service}: 必须使用停止的相同镜像版本")
    if not any(m["Type"] == "volume" and m["Destination"] == mount for m in info["Mounts"]):
        raise RuntimeError(f"{service}: 恢复挂载不匹配")
    entries = subprocess.check_output(["docker", "run", "--rm", "--volumes-from", f"{cid}:ro",
                                       "alpine:3.20", "find", mount, "-mindepth", "1", "-maxdepth", "1"])
    if entries.strip():
        raise RuntimeError(f"{service}: 目标不是空卷，停止以保留原数据")
    targets[service] = cid
for service, cid in targets.items():
    with (backup / f"{service}.tar").open("rb") as content:
        subprocess.run(["docker", "run", "--rm", "-i", "--volumes-from", cid,
                        "alpine:3.20", "tar", "-C", mounts[service], "-xf", "-"],
                       stdin=content, check=True)
```

归档只使用自己在停机环境生成并保留Hash的备份。恢复写入中断时保持目标停止，保留原归档；重新准备新的空目标，不在半恢复目录上盲目叠加覆盖。

恢复后 `docker compose up -d`，先跑只读smoke，再核对已知资料的原文件下载与Hash、当前版本/发布代次、Dense/Sparse一致性、会话/复习历史和任务状态。只有这些真实加载与业务读取通过，才能记录恢复成功；tar命令退出0不能证明业务可恢复。模型验证另行按预算进行。
