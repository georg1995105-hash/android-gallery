Видео для MosaicFollowTest: кошка (skimage chelsea, public domain) движется по фото ракеты (skimage rocket, public domain),
3 с, 30 к/с, 640×428. follow_rot.mp4 — те же кадры, записанные повёрнутыми, с поворотом в метаданных (как у вертикальных видео телефона).
Сборка: tools/track/make_follow_videos.py <каталог>, затем ffmpeg (команды — в шапке скрипта).
follow_cut.mp4 — склейка: объект («логотип», кошка skimage) на фото ракеты → 1,2 с крупного плана астронавта (skimage, public domain) без объекта →
снова ракета, объект сдвинут. Рамки объекта по кадрам — follow_cut_gt.txt («-» — объекта нет).

follow_wrist.mp4 — полностью нарисованный человек с часами: кисть движется независимо от туловища,
маска должна оставаться 56×50 пикселей и закрывать именно часы. Генератор tools/track/make_articulated_video.py.

follow_pedestrians.mp4 — первые 4 с настоящей съёмки пешеходов из OpenCV samples/data/vtest.avi,
https://github.com/opencv/opencv/blob/4.x/samples/data/vtest.avi . Уменьшено до 640×480, 10 fps.
AutomaticMosaicUiTest рисует область через интерфейс, проверяет автоматический запуск, движение и экспорт.
