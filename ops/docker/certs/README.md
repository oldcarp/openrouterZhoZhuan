# TLS 证书目录

`docker compose --profile proxy up -d` 会从以下位置读取证书：

- `ops/docker/certs/tls.crt`：完整证书链（PEM）。
- `ops/docker/certs/tls.key`：私钥（PEM）。

生产环境应由 ACME 客户端、云证书服务或企业证书系统签发并定期续期。证书和私钥已被 `.gitignore` 排除，禁止提交到仓库。也可在 `ops/docker/.env` 中用 `RELAY_TLS_CERT_PATH` / `RELAY_TLS_KEY_PATH` 指向宿主机上的安全路径。

如由云负载均衡终止 TLS，可不启用内置 `proxy` profile；此时应继续限制源站仅接受负载均衡器访问，并由负载均衡器覆盖客户端提交的 `X-Forwarded-For`。
