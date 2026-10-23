# 界面设计规范

## 主参考与复刻范围

2026-10-23：按用户最新要求替换上一版界面。主参考为 UINice 收录的 Square UI 完整应用 Taskplus Dashboard 5 浅色版：
- 收录：https://uinice.com/site/square-ui
- 实际页面：https://square-ui-dashboard-5.vercel.app/
- 同系资料浏览参考：https://square-ui-files.vercel.app/

根据公开页面独立实现 Vue 布局，不复制 React 模板源码、品牌、人物资料或演示数据。参考其浅灰导航外框、内嵌白色面板、黑色操作、彩色线性图标、细分割线、紧凑列表与主次双栏。RewampUI 补充主按钮流光、导航选中背景滑动、资料入口聚光与纸页展开、问答流体球；根据公开演示独立实现 Vue/CSS，未复制上游源码或增加动画依赖。

## 锁定的布局系统

- 应用总宽上限 1560px，居中；外侧保留 24px 起的留白，超宽屏自然扩大两侧空白。
- 左导航 216px，浅色使用浅灰底、黑色品牌块和白色选中项；深色对应深灰底、浅色品牌块和深色选中项，保留分色图标。禁止恢复靛蓝整行底色。
- 右侧是独立主题面板，边框与 12px 圆角；顶部 56px 路径栏，内容最大 1120px，内边距 36px。
- 复习中心采用主队列加 228px 概览侧栏，不再使用全屏四张大指标卡。空状态为队列内紧凑内容。
- 面试准备采用左侧竖向步骤、右侧材料表单；历史与学习路径在下方分栏。
- 题库采用配置和任务侧栏、题目主列表；简历采用左侧上传、右侧记录与版本。
- 所有管理页使用相同边框、间距、表头、按钮和内容宽度；表格在自己的容器内滚动。
- 960px 以下导航转为紧凑顶部导航；640px 以下双栏堆叠，控件保持可访问名称。

## 颜色、排版与交互

- 背景 #f2f4f7，内容 #fff，正文 #202124，次级 #626873，边框 #dfe3e9，主操作 #202124。
- 图标按导航语义使用紫、青、蓝、橙、绿；颜色不作为唯一状态信号。
- 正文 15px，页面标题 26px，模块标题 16px；导航 14px，主要控件文字 13px；控件 38–42px，面板圆角 10px。
- 页面短距进入、导航图标轻移、选项滑动、抽屉打开关闭；尊重 prefers-reduced-motion。
- 动效参考：[Shimmer Button](https://www.rewampui.com/components/shimmer-button)、[Morphing Tab Navbar](https://www.rewampui.com/components/morphing-tab-navbar)、[Folder Tab Card](https://www.rewampui.com/components/folder-tab-card)、[Fluid Morph Orb](https://www.rewampui.com/components/fluid-morph-orb)。借鉴流光、选中背景迁移、文件层次与流体材质，适配现有业务入口，不照搬演示页布局。
- 动效限制在按钮、导航、资料入口及 28px 问答指示球；禁用操作停止流光，减少动态效果偏好下关闭动画和聚光，键盘焦点保留。
- 保持原始业务文案。避免不必要的辅助标签和说明，让布局本身传达信息；保留表单标签、错误、状态和可访问名称。

## 组件边界

App 负责唯一的外框和页面宽度；WorkspaceHeader 负责导航与原有命令定位。各 route 只编排原有业务组件。InterviewSetupForm 保留步骤状态与字段，资料组件保留 KeepAlive、阅读定位和全部事件。后端、数据模型及付费调用逻辑不变。

## 黑白主题与场景背景

2026-10-23：增加浅色、深色两套完整主题。浅色沿用白色面板；深色使用 #1c222d 面板、#edf1f8 正文与 #aab5c7 次级文字，保留语义图标色。输入框、表格、弹窗、状态提示、选中项与主按钮均使用语义变量，原有流光效果也随主题调整。

- 路径栏右侧为太阳/月亮切换按钮；首次跟随系统，主动切换后保存在 `java-interview-theme`。head 中在应用加载前设置主题，减少首屏闪白；存储不可用仍允许本页切换。
- 场景固定在页面外层，导航采用高不透明度底色；内容面板顶部叠加同一场景并向实色渐隐。表单、复习队列与阅读/问答面板保持实色，避免图片干扰小字。不增加宣传文案、背景切换配置或新的动画依赖。
- 两张图均为第三方发布的星铁相关插画，非已核实的官方素材。保留原画署名；仅缩小并转为 WebP，未裁除署名或修改画面。未取得可商用或再授权声明，不将站点下载入口视为授权证明。

| 本地资源 | 来源与作者线索 | 本地处理 |
| --- | --- | --- |
| `frontend/public/backgrounds/astral-snow.webp` | [Wallhaven og2m75](https://wallhaven.cc/w/og2m75)，作者标签 wboss，[Pixiv 作者主页](https://www.pixiv.net/en/users/23291755) | 保留 2370×1000，WebP 质量 83，约 287 KiB；浅色雪景 |
| `frontend/public/backgrounds/astral-depths.webp` | [Wallhaven yqkr6g](https://wallhaven.cc/w/yqkr6g)，上传者 Izumi123，页面链接的[来源动态](https://www.bilibili.com/opus/1255659497464004692) | 5311×2988 缩小为 2400×1350，WebP 质量 83，约 446 KiB；深色蓝色场景 |
