# 开源参考清单

调研日期：2026-12-24。原则：借鉴架构与算法，代码引用前逐一核对许可证；Ultralytics YOLO 权重为 AGPL-3.0，商用需注意。

## 检测骨架（安卓端侧推理）

- **nihui/ncnn-android-yolo11** — NCNN + YOLO11 安卓实时检测样例，含模型转换指南（ultralytics → torchscript → pnnx → ncnn）。我们的检测层以此为骨架。
  https://github.com/nihui/ncnn-android-yolo11
- **nihui/ncnn-android-yolov8** — 同上，YOLOv8 版，资料更多。
  https://github.com/nihui/ncnn-android-yolov8
- **Tencent/ncnn** — 推理框架本体。
  https://github.com/Tencent/ncnn

## 同类产品参考（HUD / 预警逻辑 / UI）

- **jeaxwdd/TrafficAI** — 手机端全离线 YOLOv8n INT8（ONNX Runtime），HUD 叠加、行人在路径内变红警告、骑手与摩托合并框（不误报行人）、GPS 车速融合判断 MOVING/STOPPED、状态需持续 1 秒才切换防闪烁。**最值得借鉴**：骑手合并、状态防抖、HUD 设计。
  https://github.com/jeaxwdd/TrafficAI
- **malikabdl/Lajur** — 安卓车机 3D ADAS，YOLOv8n + 3D 道路视图 + 碰撞警告，AGPL-3.0。借鉴 3D 视图与警告呈现，不直接抄代码。
  https://github.com/malikabdl/Lajur
- **saksham-seth/NeuralDrive** — 单目行车记录仪前向碰撞预警：跟踪车辆行人，用道路几何估距，TTC（碰撞时间）过短才警告。借鉴 TTC 思路替代单纯框面积增长率。
  https://github.com/saksham-seth/NeuralDrive
- **IanO7/Advanced-Driving-Assistance**（MIT）— MiDaS 单目深度 + YOLO，两阶段警报（感知→风险），车道偏离用边缘检测+Hough。借鉴两阶段警报与 LDW 经典 CV 路线。
  https://github.com/IanO7/Advanced-Driving-Assistance

## 红绿灯状态

- **nineRishav/Traffic_Light_Sign**（MIT）— YOLOv8 四分类灯态（红/黄/绿/灭）+ IoU 跟踪 + 跨类别 NMS 防同一灯同时报红绿，S2TLD 数据集验证。借鉴跨类别 NMS 与灯态跟踪。
  https://github.com/nineRishav/Traffic_Light_Sign
- 备选轻量路线：COCO 检测 traffic light 后裁剪看颜色，不需额外模型。

## 二期微调数据

- **TLD 尾灯数据集** — 15.2 万帧刹车灯/转向灯标注，Hugging Face: ChaiJohn/TLD。云端免费 GPU 微调刹车灯模型。
- **S2TLD** — 上海交大红绿灯小目标数据集。

## 采纳决策

1. 检测骨架：nihui NCNN YOLO11 路线（零训练 COCO 权重）。
2. 预警逻辑：自研 AlertEngine，吸收 TrafficAI 的骑手合并与 1 秒防抖、NeuralDrive 的 TTC 思路。
3. UI：HUD 极简风，参考 TrafficAI 的角标框 + 状态色，默认只显示警报等级，不堆信息。
4. 许可证红线：AGPL 项目（Lajur、Ultralytics 权重）只借鉴不复制代码；MIT 项目引用需保留版权声明。
