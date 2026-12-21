# 测试验证报告

**结论：受阻**

库存申请单运行态验收：AC-01、AC-02、AC-06、AC-07 通过；AC-03、AC-04、AC-05 因提交插件类未加载受阻；AC-08、AC-09、AC-10 未执行。

## 测试范围与环境

- 目标：核验本次业务需求
- 应用：库存业务管理
- 测试数据：本次任务专用测试记录

## 实际测试结果

| 业务操作 | 预期结果 | 实际结果 | 结论 | 证据 |
| --- | --- | --- | --- | --- |
| AC-03 | — | — | 受阻 | 提交操作抛出 java.lang.ClassNotFoundException: kdec.ierp8.showcloud.showapp.KcsqdSubmitEntryCountValidator，无法执行插件校验。 |
| AC-04 | — | — | 受阻 | 提交操作因插件类未加载抛出 ClassNotFoundException，状态仍为暂存。 |
| AC-05 | — | — | 受阻 | 提交链路被插件类未加载阻断，无法进入已提交/已审核状态，审核与删除控制未执行。 |
| AC-08 | — | — | 未执行 | 未取得稳定的保存拒绝回执；清空申请日期后页面弹出日期控件，未完成干净反例。 |
| AC-09 | — | — | 未执行 | 同物料多行场景未执行。 |
| AC-10 | — | — | 未执行 | 单据编号重复保存场景未执行。 |

<details>
<summary>已通过的检查 (4)</summary>

| 业务操作 | 预期结果 | 实际结果 | 结论 | 证据 |
| --- | --- | --- | --- | --- |
| 新增库存申请单 KCSQD202612210004，录入表头与物料明细后保存。 | 保存成功，单据记录生成并出现在列表中。 | 保存成功提示“保存成功。”，重开后表头与物料明细一致；列表回读显示 KCSQD202612210004。 | 通过 | 见实际结果 |
| 将 KCSQD202612210001 的申请数量改为 0 后保存。 | 保存被拦截并提示“申请数量必须大于 0”。 | 页面提示“请填写物料明细第1行：申请数量。物料明细第1行，申请数量必须大于 0”，保存被拒绝，状态仍为暂存。 | 通过 | 见实际结果 |
| 在物料明细分录选择物料“笔记本”。 | 规格型号与计量单位自动带出且只读。 | 规格型号自动带出 m，计量单位自动带出 天，两字段 editable=false。 | 通过 | 见实际结果 |
| 打开库存申请单列表并按单据编号查询。 | 仅命中符合条件的单据，并按创建时间降序显示。 | 列表显示 KCSQD202612210004（2026-12-21 17:10:27）在 KCSQD202612210001（2026-12-21 16:53:14）之前，创建时间降序；精确查询可命中 KCSQD202612210004。 | 通过 | 见实际结果 |

</details>

## 问题与未验证范围

- AC-03: 提交操作抛出 java.lang.ClassNotFoundException: kdec.ierp8.showcloud.showapp.KcsqdSubmitEntryCountValidator，无法执行插件校验。
- AC-04: 提交操作因插件类未加载抛出 ClassNotFoundException，状态仍为暂存。
- AC-05: 提交链路被插件类未加载阻断，无法进入已提交/已审核状态，审核与删除控制未执行。
- AC-08: 未取得稳定的保存拒绝回执；清空申请日期后页面弹出日期控件，未完成干净反例。
- AC-09: 同物料多行场景未执行。
- AC-10: 单据编号重复保存场景未执行。
- 编号: D5<br>事项: 状态流转<br>口径: 沿用平台标准单据流转：保存（暂存）→ 提交 → 审核；单据编号沿用平台编号规则并校验唯一<br>来源: 专家建议<br>影响的验收项: AC-01、AC-04、AC-05、AC-10<br>若推翻的影响: 流转与按钮行为需重新定义
- 编号: D6<br>事项: 行粒度<br>口径: 物料明细分录一行 = 一个物料的一次申请数量；同一物料允许多行，数量校验逐行进行<br>来源: 专家建议<br>影响的验收项: AC-02、AC-03、AC-06、AC-09<br>若推翻的影响: 数量校验与汇总口径需调整
- 编号: D7<br>事项: 数量口径<br>口径: 申请数量必填且必须大于 0，允许小数<br>来源: 专家建议<br>影响的验收项: AC-02<br>若推翻的影响: 校验规则与提示需调整
- 编号: D8<br>事项: 出库联动<br>口径: 本期不与出库单联动、不扣减库存，审核通过即视为领料凭据<br>来源: 专家建议<br>影响的验收项: AC-05<br>若推翻的影响: 如需联动须扩大范围并新增验收项
- 编号: D9<br>事项: 字段与默认值<br>口径: 表头“申请用途”“备注”、分录“需求日期”“明细备注”为领用申请常用结构；申请人默认当前登录用户、申请日期默认当前日期<br>来源: 专家建议<br>影响的验收项: AC-01<br>若推翻的影响: 字段表与相关验收需调整

<!-- structured-report:v1
{"decision":"blocked","summary":{"objective":"Verify the current business requirements","changedBehavior":"库存申请单运行态验收：AC-01、AC-02、AC-06、AC-07 通过；AC-03、AC-04、AC-05 因提交插件类未加载受阻；AC-08、AC-09、AC-10 未执行。","nonGoals":[],"riskLabels":[]},"environment":{"name":"库存业务管理","version":"Not recorded","dataProfile":"Task-owned test records","configuration":"{\"baseUrl\":\"http://127.0.0.1:8881/ierp\",\"appCode\":\"kdec_kcywsys\"}"},"verification":[{"checkId":"AC-01","type":"E2E/UI","status":"passed","evidence":"保存成功提示“保存成功。”，重开后表头与物料明细一致；列表回读显示 KCSQD202612210004。","plan":[{"requirementId":"AC-01","kind":"interaction","action":"新增库存申请单 KCSQD202612210004，录入表头与物料明细后保存。","expected":"保存成功，单据记录生成并出现在列表中。"}],"observation":{"method":"browser","actor":"expert","reference":"保存成功提示“保存成功。”，重开后表头与物料明细一致；列表回读显示 KCSQD202612210004。"},"assertions":[{"requirementId":"AC-01","kind":"interaction","action":"新增库存申请单 KCSQD202612210004，录入表头与物料明细后保存。","expected":"保存成功，单据记录生成并出现在列表中。","actual":"保存成功提示“保存成功。”，重开后表头与物料明细一致；列表回读显示 KCSQD202612210004。","status":"passed"}]},{"checkId":"AC-02","type":"E2E/UI","status":"passed","evidence":"页面提示“请填写物料明细第1行：申请数量。物料明细第1行，申请数量必须大于 0”，保存被拒绝，状态仍为暂存。","plan":[{"requirementId":"AC-02","kind":"interaction","action":"将 KCSQD202612210001 的申请数量改为 0 后保存。","expected":"保存被拦截并提示“申请数量必须大于 0”。"}],"observation":{"method":"browser","actor":"expert","reference":"页面提示“请填写物料明细第1行：申请数量。物料明细第1行，申请数量必须大于 0”，保存被拒绝，状态仍为暂存。"},"assertions":[{"requirementId":"AC-02","kind":"interaction","action":"将 KCSQD202612210001 的申请数量改为 0 后保存。","expected":"保存被拦截并提示“申请数量必须大于 0”。","actual":"页面提示“请填写物料明细第1行：申请数量。物料明细第1行，申请数量必须大于 0”，保存被拒绝，状态仍为暂存。","status":"passed"}]},{"checkId":"AC-03","type":"E2E/UI","status":"blocked","evidence":"提交操作抛出 java.lang.ClassNotFoundException: kdec.ierp8.showcloud.showapp.KcsqdSubmitEntryCountValidator，无法执行插件校验。"},{"checkId":"AC-04","type":"E2E/UI","status":"blocked","evidence":"提交操作因插件类未加载抛出 ClassNotFoundException，状态仍为暂存。"},{"checkId":"AC-05","type":"E2E/UI","status":"blocked","evidence":"提交链路被插件类未加载阻断，无法进入已提交/已审核状态，审核与删除控制未执行。"},{"checkId":"AC-06","type":"E2E/UI","status":"passed","evidence":"规格型号自动带出 m，计量单位自动带出 天，两字段 editable=false。","plan":[{"requirementId":"AC-06","kind":"interaction","action":"在物料明细分录选择物料“笔记本”。","expected":"规格型号与计量单位自动带出且只读。"}],"observation":{"method":"browser","actor":"expert","reference":"规格型号自动带出 m，计量单位自动带出 天，两字段 editable=false。"},"assertions":[{"requirementId":"AC-06","kind":"interaction","action":"在物料明细分录选择物料“笔记本”。","expected":"规格型号与计量单位自动带出且只读。","actual":"规格型号自动带出 m，计量单位自动带出 天，两字段 editable=false。","status":"passed"}]},{"checkId":"AC-07","type":"E2E/UI","status":"passed","evidence":"列表显示 KCSQD202612210004（2026-12-21 17:10:27）在 KCSQD202612210001（2026-12-21 16:53:14）之前，创建时间降序；精确查询可命中 KCSQD202612210004。","plan":[{"requirementId":"AC-07","kind":"interaction","action":"打开库存申请单列表并按单据编号查询。","expected":"仅命中符合条件的单据，并按创建时间降序显示。"}],"observation":{"method":"browser","actor":"expert","reference":"列表显示 KCSQD202612210004（2026-12-21 17:10:27）在 KCSQD202612210001（2026-12-21 16:53:14）之前，创建时间降序；精确查询可命中 KCSQD202612210004。"},"assertions":[{"requirementId":"AC-07","kind":"interaction","action":"打开库存申请单列表并按单据编号查询。","expected":"仅命中符合条件的单据，并按创建时间降序显示。","actual":"列表显示 KCSQD202612210004（2026-12-21 17:10:27）在 KCSQD202612210001（2026-12-21 16:53:14）之前，创建时间降序；精确查询可命中 KCSQD202612210004。","status":"passed"}]},{"checkId":"AC-08","type":"E2E/UI","status":"not-run","evidence":"未取得稳定的保存拒绝回执；清空申请日期后页面弹出日期控件，未完成干净反例。"},{"checkId":"AC-09","type":"E2E/UI","status":"not-run","evidence":"同物料多行场景未执行。"},{"checkId":"AC-10","type":"E2E/UI","status":"not-run","evidence":"单据编号重复保存场景未执行。"}],"coverage":{"acceptance":"Current business acceptance scope","riskLabels":[],"mandatoryAcceptance":[{"id":"AC-01","source":"库存申请单-PRD.md §2. 需求口径 来源：用户确认","surface":"user-interface","evidenceKinds":["interaction"],"status":"not-verified","checkIds":["AC-01"]},{"id":"AC-05","source":"库存申请单-PRD.md §2. 需求口径 来源：用户确认","surface":"user-interface","evidenceKinds":["other"],"status":"not-verified","checkIds":["AC-05"]},{"id":"AC-02","source":"库存申请单-PRD.md §4. 验收标准","surface":"user-interface","evidenceKinds":["interaction"],"status":"not-verified","checkIds":["AC-02"]},{"id":"AC-03","source":"库存申请单-PRD.md §4. 验收标准","surface":"user-interface","evidenceKinds":["other"],"status":"not-verified","checkIds":["AC-03"]},{"id":"AC-04","source":"库存申请单-PRD.md §4. 验收标准","surface":"user-interface","evidenceKinds":["other"],"status":"not-verified","checkIds":["AC-04"]},{"id":"AC-06","source":"库存申请单-PRD.md §4. 验收标准","surface":"user-interface","evidenceKinds":["interaction"],"status":"not-verified","checkIds":["AC-06"]},{"id":"AC-07","source":"库存申请单-PRD.md §4. 验收标准","surface":"user-interface","evidenceKinds":["interaction"],"status":"met","checkIds":["AC-07"]},{"id":"AC-08","source":"库存申请单-PRD.md §4. 验收标准","surface":"user-interface","evidenceKinds":["other"],"status":"not-verified","checkIds":["AC-08"]},{"id":"AC-09","source":"库存申请单-PRD.md §4. 验收标准","surface":"user-interface","evidenceKinds":["other"],"status":"not-verified","checkIds":["AC-09"]},{"id":"AC-10","source":"库存申请单-PRD.md §4. 验收标准","surface":"user-interface","evidenceKinds":["other"],"status":"not-verified","checkIds":["AC-10"]}]},"defects":[],"skippedChecks":["AC-03: 提交操作抛出 java.lang.ClassNotFoundException: kdec.ierp8.showcloud.showapp.KcsqdSubmitEntryCountValidator，无法执行插件校验。","AC-04: 提交操作因插件类未加载抛出 ClassNotFoundException，状态仍为暂存。","AC-05: 提交链路被插件类未加载阻断，无法进入已提交/已审核状态，审核与删除控制未执行。","AC-08: 未取得稳定的保存拒绝回执；清空申请日期后页面弹出日期控件，未完成干净反例。","AC-09: 同物料多行场景未执行。","AC-10: 单据编号重复保存场景未执行。"],"residualRisks":["编号: D5\n事项: 状态流转\n口径: 沿用平台标准单据流转：保存（暂存）→ 提交 → 审核；单据编号沿用平台编号规则并校验唯一\n来源: 专家建议\n影响的验收项: AC-01、AC-04、AC-05、AC-10\n若推翻的影响: 流转与按钮行为需重新定义","编号: D6\n事项: 行粒度\n口径: 物料明细分录一行 = 一个物料的一次申请数量；同一物料允许多行，数量校验逐行进行\n来源: 专家建议\n影响的验收项: AC-02、AC-03、AC-06、AC-09\n若推翻的影响: 数量校验与汇总口径需调整","编号: D7\n事项: 数量口径\n口径: 申请数量必填且必须大于 0，允许小数\n来源: 专家建议\n影响的验收项: AC-02\n若推翻的影响: 校验规则与提示需调整","编号: D8\n事项: 出库联动\n口径: 本期不与出库单联动、不扣减库存，审核通过即视为领料凭据\n来源: 专家建议\n影响的验收项: AC-05\n若推翻的影响: 如需联动须扩大范围并新增验收项","编号: D9\n事项: 字段与默认值\n口径: 表头“申请用途”“备注”、分录“需求日期”“明细备注”为领用申请常用结构；申请人默认当前登录用户、申请日期默认当前日期\n来源: 专家建议\n影响的验收项: AC-01\n若推翻的影响: 字段表与相关验收需调整"],"baselineUpdates":[]}
-->
