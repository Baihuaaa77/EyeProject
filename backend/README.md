# 后端与离线评估

账号、同步、导出和 AI 服务见 [Ktor 服务端](server/SERVER.md)与[部署说明](../docs/后端部署说明.md)。移动端的自测规则由 [shared/screening](../shared/SHARED.md) 执行。

本目录的 [screening_model.py](screening_model.py) 是单独运行的逻辑回归研究原型，仅用 Python 标准库。它不向 App 下发模型。研究分数未经校准，不能当作诊断概率。

## 先检查记录版本

- 可用任务、输入版本及特征顺序看脚本的 `INPUT_VERSIONS` 和 `FEATURES`。脚本支持干眼、老视和眼位，不含色觉。
- 干眼检查顶层 `assessmentVersion`、`valid`、`features`，其他两项检查 `assessment` 内的 `modelVersion`、`quality` 和 `features`。版本不符、质量不足或缺键时拒绝读取。
- **当前眼位记录与该离线原型有版本差异。** 先对照目标分支的 `ScreeningAssessmentModel.VERSION` 和脚本的 `INPUT_VERSIONS["STRABISMUS"]`。需要迁移时核对特征定义、质量条件和样本分组，不能只替换版本字符串。

## 复现实验

每个病种分别准备会话 JSON 和标签 CSV。标签须来自独立确认，不能用 App 自评结论。一个受试者的多次测试使用同一脱敏编号。以下为格式示例。

```csv
session,subject_id,label
presbyopia_123.json,P001,1
presbyopia_456.json,P002,0
```

在仓库根目录运行，数据和模型路径替换为实际本地路径，避免将个体记录入库。

```powershell
python -m unittest discover -s backend -p "test_*.py"
python backend/screening_model.py train --kind PRESBYOPIA --sessions data/presbyopia --labels data/presbyopia_labels.csv --out data/presbyopia_model.json
python backend/screening_model.py predict --model data/presbyopia_model.json --session data/presbyopia/presbyopia_123.json
```

脚本按受试者划分留出集，每类至少 5 名不同受试者是程序运行条件。输出留出集结果时注明样本量与限制。[旧设计与记录说明](../docs/archive/services/离线评估模型旧稿.md)保留早期规则。
