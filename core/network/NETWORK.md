# core:network

云端接口的唯一网络数据源（NIA `XNetworkDataSource`）。契约来自 `shared/sync`，服务端见 `backend/server`。

## 结构

| 类型 | 说明 |
|---|---|
| `EyeNetworkDataSource` | 接口：注册、登录、刷新、登出、账号、同意、上传记录、导出、注销、AI 解读（`explain`）、AI 综合建议（`advise`）；结果为 `NetworkResult`（成功 / `HttpError` 带稳定错误代码 / `Unreachable`） |
| `HttpEyeNetworkDataSource` | `HttpURLConnection` 实现，IO 线程执行；不记录请求体与令牌 |
| `di/NetworkModule` | Hilt 绑定 |

## 服务器地址

安卓 [ServerAddressStore](src/main/java/com/zkyjss/eyeproject/core/network/ServerAddressStore.kt) 用 StateFlow 暴露地址。`HttpEyeNetworkDataSource` 在请求时读取当前值。

1. 优先读取 `eye_server` 中已保存的值。明确存入空串表示关闭云端。
2. 未保存时读取构建常量 `BuildConfig.API_BASE_URL`。在 [build.gradle.kts](build.gradle.kts) 中，Gradle 属性 `-Peyeproject.apiBaseUrl=...` 优先于根 `local.properties` 的同名属性。
3. 构建常量为空时回退到 `SyncContract.DEFAULT_SERVER`。iOS 的 `CloudClient` 在无持久化地址时也回退到这个常量。空构建参数不能关闭默认地址。

地址格式看 `SyncContract.SERVER_ADDRESS`。记录上传仍要满足[数据层的同步条件](../data/DATA.md#上传条件)。联调前核对生效地址，勿用真实个人记录做测试。

- 模拟器连本机开发服务：`eyeproject.apiBaseUrl=http://10.0.2.2:8080`
- 明文 HTTP 只在 debug 构建允许（`app/src/debug/res/xml/network_security_config.xml`），release 只允许 HTTPS。

## 依赖

`api(shared:sync)`（DTO 对上层可见）；被 `core:data` 使用。令牌保存与刷新、重试策略不在本模块。
