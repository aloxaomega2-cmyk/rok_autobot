# YOLO model on Android: Rise of Kingdoms gems

This branch is configured for the supplied YOLO11s ONNX model.

## Confirmed model contract

- Input tensor: `images`, float32, `[1, 3, 1280, 1280]`.
- Output tensor: `output0`, float32, `[1, 15, 33600]`.
- Input layout: RGB, NCHW, normalized to `[0, 1]`.
- Output layout: 4 box values + 11 class scores, without embedded NMS.
- Decoder: center-width-height boxes, class argmax, class-aware NMS, reverse letterbox mapping.

Class IDs are significant and must remain in this order:

| ID | Class |
|---:|---|
| 0 | `barb` |
| 1 | `city-btn` |
| 2 | `find-btn` |
| 3 | `gem-z-out` |
| 4 | `gem-zoom` |
| 5 | `mstt_attacking` |
| 6 | `mstt_farming` |
| 7 | `mstt_iddle` |
| 8 | `mstt_marching` |
| 9 | `mstt_returning` |
| 10 | `sbor` |

## Install and diagnose

1. Install the Debug APK from the GitHub Actions artifact.
2. Copy `best.onnx` or `bot_onnx.zip` to the phone.
3. Open the app and choose **Нейросетевое зрение • YOLO → Загрузить ONNX**.
4. Select the supplied model file.
5. Choose a Rise of Kingdoms screenshot in **Скриншот**.
6. Tap **Проверить распознавание** and inspect labels, confidence values, and screen coordinates.

The model is imported into the app's private storage and loaded from there. It is not bundled into Git.

## First-test safety

This build is for model and screen-coordinate validation. Do not enable automatic game actions yet. First confirm that gem boxes align with both map zoom levels, march-state labels match the visible march indicators, and `sbor` is actually the gather button. The diagnostic screen does not establish that a complete gem-gathering loop is validated.

## Runtime notes

- ONNX Runtime Android, CPU execution provider in this build.
- Class-aware NMS caps pre-NMS candidates per class to bound processing time.
- Letterbox coordinates are mapped back to the source screenshot dimensions.
- The current capture and game automation modules remain subject to device testing.


## Device validation report

The user tested the imported model on a Redmi Note 14 5G running HyperOS 3:

- Gem detections worked at both map zoom levels.
- Gem detections worked near screen edges.
- Multiple gem deposits were detected in one frame.
- Mixed march states were correctly distinguished in the tested screenshots: farming, marching, idle, and returning.
- The `city-btn` control was detected on all tested map screenshots.
- The `mstt_attacking` and `sbor` classes have not yet been explicitly confirmed by the user's report.

The app now includes a frame analyzer that counts these classes and provides a non-interactive next-step recommendation. The scheduler is restricted to the gem observation module; legacy building, troop-training, academy, fog, and generic-resource routines are not scheduled by this branch. No in-game taps or swipes are performed by the current gem observation pass.

## Configurable march limits

The profile stores:
- `totalMarchSlots`: configured total march slots for the account (1–7).
- `maxGemGatherMarches`: maximum marches to commit to the gem-gathering cycle (1 up to the total).

A returning march is treated as occupied until the detector reports it as idle. Attacking marches are counted separately and are never selected by this observation layer.


## Gem dispatch decision logic

The analyzer no longer requires YOLO to detect `sbor` before it can plan a gather. The user reported that this button was represented by only one positive training image, so its detector confidence/recall is not considered reliable enough to gate the workflow.

After a gem deposit and its detail card are confirmed, the intended UI flow is:

1. Tap the fixed, verified **Сбор** action on the gem detail card.
2. If `mstt_iddle` indicates an existing free march, select that march and tap **На марш**.
3. Otherwise, if an account march slot remains available, tap **Новые войска**, leave the game's automatic troop/commander selection unchanged, and tap **На марш** on the troop-selection screen.
4. Verify that the selected idle march changed state to marching, or that the new march appeared.

The frame analyzer now chooses between `USE_EXISTING_MARCH`, `CREATE_NEW_MARCH`, and waiting states based on idle, occupied, returning, attacking, and configured slot counts. The app UI displays the selected plan.

**Important:** this build currently calculates and displays the dispatch plan only. It does not perform the button taps. The gem detail-card, existing-march selection, `Новые войска`, and troop-picker button coordinates have not yet been calibrated against supplied screenshots. The `sbor` class is therefore informational only and is not used as a precondition. Do not treat the displayed plan as confirmation that a march was sent.
