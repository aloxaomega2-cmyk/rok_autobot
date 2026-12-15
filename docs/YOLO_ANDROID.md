# YOLO model on Android

The app supports importing the trained detector from the phone's file picker. The ONNX file is intentionally not committed into Git: the uploaded model is about 37 MB and is user-specific.

## Model used by this project

The provided ONNX metadata identifies the network as **Ultralytics YOLO11s**, detection task, input size **960 × 960**, with 32 classes. Ultralytics package version in the export metadata is 8.4.239. This is why the runtime decoder handles the raw detection tensor (no end-to-end NMS) and performs class-aware NMS on-device.

Class order embedded from the exported model:
0. accaunt 1
1. accaunt 2
2. accaunt button
3. archer
4. build home
5. cavalery
6. go build
7. go citi
8. go next accaunt
9. go teach
10. help my
11. help team
12. hs
13. infantry
14. lvl up
15. new build
16. null
17. profile
18. ratysha
19. resourse
20. scout home
21. scouts
22. scouts go
23. search
24. setteing
25. siega
26. skip
27. start
28. teach home
29. train
30. troops
31. world

The spellings above are preserved exactly as stored in the model metadata so class indices remain aligned.

## Install and test

1. Build and install the APK from the GitHub Actions artifact.
2. Copy `best.onnx` to the Android phone (for example, the Downloads folder).
3. Open RoK Automation.
4. In **Нейросетевое зрение • YOLO**, tap **Загрузить ONNX** and select `best.onnx`.
5. Tap **Скриншот** and select a Rise of Kingdoms screenshot.
6. Tap **Проверить распознавание**. The app displays the detected boxes, labels, confidence scores, and center coordinates.

The app copies the selected model into its private app storage at `files/models/rok_detector.onnx`. The foreground vision engine loads the same file automatically when it starts.

## Runtime details

- ONNX Runtime Android, CPU execution provider.
- NCHW RGB float input, normalized to [0, 1].
- Letterbox resize to 960 × 960 with padding value 114.
- Confidence threshold 0.25 for the test panel and mapped detector lookups.
- Class-aware non-maximum suppression at IoU 0.45.
- The existing OpenCV template and Tesseract OCR paths remain as fallback paths for targets that are not mapped to a YOLO class.

## Current limitation

The detector integration is a vision foundation and a screenshot test tool. It does not mean every game workflow has been revalidated against the new model. The existing automation modules still need in-game testing, especially where a model class name is only an approximate match for a legacy template name.
