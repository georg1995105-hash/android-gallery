Видео для MosaicFollowTest: кошка (skimage chelsea, public domain) движется по фото ракеты (skimage rocket, public domain),
3 с, 30 к/с, 640×428. follow_rot.mp4 — те же кадры, записанные повёрнутыми, с поворотом в метаданных (как у вертикальных видео телефона).
Сборка: tools/track/make_follow_videos.py <каталог>, затем ffmpeg (команды — в шапке скрипта).
follow_cut.mp4 — склейка: объект («логотип», кошка skimage) на фото ракеты → 1,2 с крупного плана астронавта (skimage, public domain) без объекта →
снова ракета, объект сдвинут. Рамки объекта по кадрам — follow_cut_gt.txt («-» — объекта нет).
