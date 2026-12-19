---
type: improved
area: files
platforms: [android, ios, desktop]
pull_request: 7041
rollout: full
---

## zh-CN

图片编辑器的马赛克更难被还原：每个马赛克块改为从附近随机取色并叠加随机明暗扰动，随机数每次涂抹都重新生成，块颜色不再由下方像素唯一决定，AI 难以据此反推被遮盖的文字或人脸；同一张图片两次打码的结果也各不相同。编辑时看到的马赛克与保存后的图片保持一致，撤销与重做不会改变已涂的块。

## en

Image editor mosaics are now much harder to reverse: each block takes its colour from a randomly chosen nearby pixel with a random light/dark shift, using fresh secure randomness for every stroke, so the blocks no longer follow from the pixels underneath and AI de-mosaicing cannot reconstruct the hidden text or faces. Mosaicking the same image twice gives different results, while what you see in the editor still matches the saved image and undo/redo keeps blocks unchanged.

## ja

画像エディタのモザイクを復元されにくくしました。各ブロックの色を近くのランダムな画素から取り、ランダムな明暗の揺らぎを重ねます。乱数はなぞるたびに安全な乱数源から新しく生成されるため、ブロックの色が下の画素から一意に決まらず、AI による文字や顔の復元が困難になります。同じ画像に 2 回モザイクをかけても結果は異なり、編集中の表示と保存後の画像は一致し、元に戻す／やり直しでもブロックは変わりません。
