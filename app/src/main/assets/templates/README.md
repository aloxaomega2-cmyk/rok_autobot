# Шаблоны OpenCV (базовое разрешение 2400x1080)

В этой папке лежат PNG-фрагменты, используемые для распознавания интерфейса Rise of Kingdoms.

## Уже добавлены

- Переключение персонажей: `btn_profile_settings`, `btn_settings_characters`, `btn_confirm_yes`
- Общая навигация: `btn_map_world`, `btn_city_home`, `btn_close_x_white`
- Строительство: `icon_builder_idle`, `btn_upgrade_go`
- Обучение: `btn_open_training`, `btn_train_confirm`
- Сбор: `btn_map_search_go`, `res_food`, `res_wood`, `res_stone`, `res_gold`
- Академия: `building_academy`, `tab_economy`, `tab_military`, `icon_research_in_progress`, `btn_research_start`
- Разведка: `building_scout_camp`
- Уровни зданий: `btn_level_plus`, `btn_level_minus`

## Ожидают подходящих скриншотов

- Здания обучения войск: `building_barracks`, `building_stables`, `building_archery`, `building_siege`
- Уровни войск: `btn_tier_1` … `btn_tier_5`
- Сбор: кнопка `Сбор` распознаётся по тексту OCR, отдельный шаблон не нужен
- Академия: `node_tech_available` — нужен надёжный общий признак доступного узла, а не изображение одной конкретной технологии
- Городские бонусы: `bubble_food`, `bubble_wood`, `bubble_stone`, `bubble_gold`

Подтверждение строительства, помощь альянса и шаблоны всплывающих уведомлений не используются. Таймеры обучения и ускорения войск не обрабатываются.
