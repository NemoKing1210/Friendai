"use strict";
/* Russian translation of the capability map. Keys are the exact English strings used in app.js and index.html;
   anything missing here is shown in English. Tool ids (snake_case) are never translated. Keep in sync with app.js. */
const RU_PLURALS = {
  tools: ["инструмент", "инструмента", "инструментов"],
  features: ["функция", "функции", "функций"]
};

const RU = {
  "Take the helm of a free two-seat boat or launch a carried boat, wait for the owner to board and cruise under short local commands: left/right, follow coast at an offset, pause, continue and dock.": "Взять штурвал свободной двухместной лодки или спустить на воду принесённую лодку, дождаться посадки владельца и провести прогулку по коротким локальным командам: влево/вправо, держаться берега на заданном расстоянии, пауза, продолжение и причаливание.",
  "Follow the owner at a chosen distance, or follow a named same-owner teammate or the leader.": "Следовать за владельцем на выбранной дистанции либо за названным союзником или лидером.",
  "As the leader, tell one named teammate or every in-earshot teammate to follow you; refused outside the leader role or out of hearing.": "Как лидер, вели названному союзнику или всем союзникам в пределах слышимости следовать за вами; отказ вне роли лидера или вне слышимости.",
  "Ride a saddled pig or strider, or another rideable animal, to coordinates with vanilla motion.": "Проехать на осёдланной свинье или страйдере либо другом ездовом животном до координат обычным движением.",
  "Start a vanilla raid at a village center by spending a carried ominous bottle.": "Начать набег в центре деревни, потратив принесённую зловещую бутылочку.",
  "Build and operate a lever-driven piston or dispenser, a hopper feeding a chest, or a single-item redstone sorter that sends the named stackable item to one chest and other items to an overflow chest.": "Построить и запустить поршень или раздатчик с рычагом, воронку, подающую предметы в сундук, или сортировщик одного предмета, отправляющий выбранный складываемый предмет в один сундук, а остальные — в переполняющий.",
  "Sweep and loot reachable containers in a bounded structure footprint.": "Обойти и обыскать доступные контейнеры в ограниченной области строения.",
  "Loot nearby unchecked containers, stopping when the bag is full.": "Обыскать ближайшие непроверенные контейнеры, остановившись при заполненном рюкзаке.",
  /* ---- page chrome ---- */
  "Overview": "Обзор",
  "Skills & Systems": "Навыки и системы",
  "One Turn": "Один ход",
  "Memory & Data": "Память и данные",
  "Architecture": "Архитектура",
  "What the companion is": "Что такое компаньон",
  "One or more companions per owner, each with its own name and roster slot. It hears you, thinks with an LLM of your choice, and acts in the world through tools. Every block below is a group of abilities; the three branches split what it does, how it thinks and how it talks.":
    "Один компаньон на владельца. Он слышит вас, думает с помощью выбранной LLM и действует в мире через инструменты. Каждый блок ниже — группа умений; три ветки делят их на то, что он делает, как думает и как общается.",
  "Companion / branch": "Компаньон / ветка",
  "Category (click to open)": "Категория (клик — открыть)",
  "Tool the LLM can call": "Инструмент, который вызывает LLM",
  "Built-in behaviour / feature": "Встроенное поведение / функция",
  "From a sentence to a block placed": "От фразы до поставленного блока",
  "One chat or voice message becomes exactly one agent turn. Follow the arrows: dashed lines are feedback loops.":
    "Одно сообщение в чате или голосом становится ровно одним ходом агента. Идите по стрелкам: пунктир — обратная связь.",
  "Three layers, one mod": "Три слоя, один мод",
  "The server owns the companion; the client adds screens, voice and rendering; the pure-Java engine holds the logic and never imports Minecraft.":
    "Сервер владеет компаньоном; клиент добавляет экраны, голос и отрисовку; чисто-явовский движок хранит логику и никогда не импортирует Minecraft.",
  "BUILT FROM THE TOOL CATALOG AND ARCHITECTURE.MD · MIT LICENSED": "СОБРАНО ИЗ КАТАЛОГА ИНСТРУМЕНТОВ И ARCHITECTURE.MD · ЛИЦЕНЗИЯ MIT",
  "tools": "инструментов",
  "categories": "категорий",
  "LLM protocols": "протоколов LLM",
  "access levels": "уровня доступа",
  "Zoom in": "Приблизить",
  "Zoom out": "Отдалить",
  "Fit": "Вписать",
  "Fit the graph to the view": "Вписать граф в окно",
  "Reset": "Сброс",
  "Restore the original layout": "Вернуть исходную раскладку",
  "The graph library failed to load (check your connection).": "Не удалось загрузить библиотеку графов (проверьте подключение).",
  "Category": "Категория",
  "The companion": "Компаньон",
  "Branch": "Ветка",
  "Category - click to open": "Категория — клик, чтобы открыть",
  "Tool - the LLM can call it": "Инструмент — его вызывает LLM",
  "Built-in behaviour": "Встроенное поведение",
  "Source code": "Код",
  "Double-click to copy": "Двойной клик — скопировать",
  "Copied": "Скопировано",
  "Copy failed": "Не удалось скопировать",
  "Stage": "Этап",
  "Store": "Хранилище",
  "Companion": "Компаньон",
  "A Minecraft NPC bound to one owner. It lives on the server and is driven by an LLM.": "NPC в Minecraft, привязанный к одному владельцу. Живёт на сервере и управляется LLM.",

  /* ---- domains ---- */
  "Hands": "Руки",
  "World skills: everything the companion physically does.": "Навыки в мире: всё, что компаньон делает физически.",
  "Mind": "Разум",
  "Goals, plans, memory and places: how it decides and remembers.": "Цели, планы, память и места: как он решает и запоминает.",
  "Senses & Voice": "Чувства и голос",
  "How it perceives the world, hears you and talks back.": "Как он воспринимает мир, слышит вас и отвечает.",

  /* ---- Movement ---- */
  "Movement": "Передвижение",
  "Block-grid A* pathfinding that walks, falls, swims, climbs, digs, pillars and bridges within a per-tick time budget.": "Поиск пути A* по сетке блоков: ходит, падает, плавает, лазает, копает, строит столбы и мосты в рамках бюджета времени на тик.",
  "Follow the owner at a chosen distance.": "Следовать за владельцем на выбранной дистанции.",
  "Hold the current position.": "Стоять на месте.",
  "Walk through a lit portal, or build and light one from carried obsidian and flint; it records a return anchor.": "Пройти через зажжённый портал или построить и зажечь его из обсидиана и кремня; он запоминает якорь возврата.",
  "Jump once.": "Прыгнуть один раз.",
  "Auto, walk or run pace.": "Темп: авто, шаг или бег.",
  "Choose whether it follows when idle.": "Выбрать, следовать ли за владельцем в простое.",
  "Move by a relative offset.": "Сместиться на относительное расстояние.",
  "Retreat from a target.": "Отступить от цели.",
  "Walk up to a player, mob or block.": "Подойти к игроку, мобу или блоку.",
  "Circle around a point.": "Кружить вокруг точки.",
  "How close it stays to the owner.": "Как близко держаться к владельцу.",
  "A* pathfinder": "Поиск пути A*",
  "Incremental, resumable search that spreads work over ticks.": "Пошаговый поиск с возобновлением, распределяет работу по тикам.",
  "Verified orbits": "Проверенные обходы",
  "A circle reports the waypoints it really reached and names an obstructed arc as partial movement.":
    "Обход сообщает, до каких точек оно действительно дошло, и называет закрытую дугу частичным выполнением.",
  "Bounded bypass": "Ограниченный обход",
  "One wider and one narrower arc around a blocked waypoint before it is reported.":
    "Одна более широкая и одна более узкая дуга вокруг закрытой точки до того, как она будет отмечена.",
  "Dig, pillar, bridge": "Копать, столбить, мостить",
  "Breaks and places blocks when the way is blocked.": "Ломает и ставит блоки, если путь перекрыт.",
  "Breaks and places blocks when the way is blocked, and walks only a complete stair or bridge: it never stops half way up.":
    "Ломает и ставит блоки, когда путь перекрыт, и проходит только целиком построенную лестницу или мост: на полпути оно не останавливается.",
  "Stuck recovery": "Выход из застревания",
  "Re-plans when the world disagrees with the path.": "Перепланирует, если мир не совпал с маршрутом.",
  "Smooth straight lines": "Плавные прямые линии",
  "A plain run walks the fewest straight legs the body's width and head clearance allow, at any angle on open ground, so an off-axis walk no longer stops to aim at every block. A line that is not clear falls back to the searched steps.":
    "Обычный участок проходится за минимальное число прямых отрезков, которые допускают ширина тела и запас над головой, под любым углом на открытом месте: ходьба под углом больше не останавливается, чтобы прицелиться к каждому блоку. Если линия не свободна, используются шаги поиска.",
  "Clearance before a jump": "Запас места перед прыжком",
  "An ascent, a step-up nudge or a pillar jump is refused or centred under the opening when an overhang would hit the head, and a gap leap is cancelled if its landing block is gone before take-off.":
    "Подъём, толчок на ступеньку или прыжок столбом отменяется или выравнивается под проёмом, если нависающий блок заденет голову; прыжок через провал отменяется, если блок приземления исчез до отрыва.",
  "Movement hand-off": "Передача движения",
  "An interrupted walk, jump or swim stops where it is and resumes from that spot.":
    "Прерванная ходьба, прыжок или заплыв останавливается на месте и продолжается оттуда же.",

  /* ---- Mining ---- */
  "Mining & Gathering": "Добыча и сбор",
  "Collects raw materials: trees, ores, drops. Tool choice comes from item data components, never hard-coded tiers.": "Собирает сырьё: деревья, руды, выпавшие предметы. Инструмент выбирается по компонентам предмета, а не по зашитым уровням.",
  "Fell a whole tree from the base when one stance reaches it, or from the crown; a partly felled tree reports the logs left standing. A reserved target is felled exactly, never a nearer tree, and the pickup it reports counts only the logs that tree put in the bag.": "Срубить дерево целиком снизу, если до него можно дотянуться с одной позиции, или сверху; частично срубленное дерево сообщает, какие брёвна остались. Закреплённую цель рубят именно её, а не ближайшее дерево, и в собранном учитываются только брёвна, попавшие в сумку с этого дерева.",
  "Mine up to 64 blocks of a type in one call; wood comes from whole felled trees; searches once for a target you have not seen. A job reloaded mid-run resumes only the blocks it still owes.":
    "Добыть до 64 блоков одного типа за один вызов; древесину получает из целых сваленных деревьев; один раз ищет цель, которую ещё не видел. Задание, перезапущенное посреди работы, дорабатывает только оставшиеся блоки.",
  "Mine the block you point at, follow its vein, and report what was taken. For an order about what you pointed at, it also checks the block id captured when you spoke, so a block that was replaced is refused instead of mined.":
    "Добыть указанный блок, пройти по жиле и сообщить, что собрано. Напарник сверяет блок с тем, на который ты указал в момент команды, и не добывает его, если блок подменили.",
  "Mine a box, tunnel, stair, shaft or strip mine in one call, with drops and safety; a stair is carved as a walkable passage, fallback descents stay within the target depth, and uncleared solid cells are reported; a count larger than the region is capped and the result names both numbers.":
    "Выкопать котлован, тоннель, лестницу, шахту или штрек с безопасным сбором добычи. По лестнице можно пройти, запасные спуски ограничены глубиной цели, а неубранные твёрдые блоки указываются в отчёте; запрос больше области ограничивается её объёмом, и результат называет оба числа.",
  "Collect every drop in the radius in one call.": "Подобрать все выпавшие предметы в радиусе за один вызов.",
  "Scan for trees.": "Найти деревья.",
  "Scan for blocks and ore veins, naming what is observed now, what is only remembered, and whether a stance could start each one.": "Найти блоки и рудные жилы, указывая, что видно сейчас, что только запомнено и можно ли начать добычу с соседней позиции.",
  "List blocks the companion placed earlier.": "Список блоков, поставленных компаньоном раньше.",
  "Vein follower": "Следование за жилой",
  "Mines a whole vein, not one block.": "Добывает всю жилу, а не один блок.",
  "Tool selection": "Выбор инструмента",
  "Picks the best tool from the main hand, the offhand and the bag, swapping a useful offhand tool into the main hand.":
    "Берёт лучший инструмент из главной руки, левой руки и сумки, перекладывая полезный инструмент из левой руки в главную.",
  "Safe digging": "Безопасное копание",
  "Checks support and hazards before approaching.": "Проверяет опору и опасности перед подходом.",
  "Smooth descent": "Плавный спуск",
  "A mining descent walks the run of consecutive step-downs its look-ahead already verified as one route, instead of stopping to plan again at every landing.":
    "Спуск при добыче проходит серию последовательных шагов вниз, уже проверенных заглядыванием вперёд, как один маршрут, а не останавливается, чтобы планировать заново на каждой посадке.",
  "Catch platform": "Ловящая площадка",
  "Builds a block under a valuable drop over lava, a hole or the void, mines, then takes it back.":
    "Ставит блок под ценной добычей над лавой, ямой или пустотой, добывает и затем убирает его.",
  "Fluid sealing": "Перекрытие жидкостей",
  "Plugs water or lava beside a mining target with a carried block before breaking it, and refuses with the fluid named when nothing can plug it.":
    "Затыкает воду или лаву рядом с целью добычи переносимым блоком до того, как её сломать, и отказывается с названием жидкости, если заткнуть нечем.",

  "Plan a coherent survival base with a furnished home, farm, mine entrance and connected road corridors.": "Спланировать связную базу выживания с обставленным домом, фермой, входом в шахту и соединёнными дорожными коридорами.",
  "Show a planned base's facilities, style, materials and next stage.": "Показать объекты запланированной базы, стиль, материалы и следующий этап.",
  "Inspect the current base plan and verified progress.": "Осмотреть текущий план базы и подтверждённый прогресс.",
  "Build one stage of the planned base and mark it verified.": "Построить один этап запланированной базы и отметить его подтверждённым.",
  /* ---- Building ---- */
  "Building": "Строительство",
  "Places blocks through a fake player so vanilla rules and protection apply. Blueprints up to 32x32x32.": "Ставит блоки через фейкового игрока, поэтому действуют ванильные правила и защита. Чертежи до 32x32x32.",
  "Place one block.": "Поставить один блок.",
  "Recognize a remembered house's enclosed rooms and floors, walk inside and furnish the intended room with carried beds, chests and crafting tables while keeping doors, stairs and passages open.": "Распознать замкнутые комнаты и этажи запомненного дома, войти внутрь и обставить выбранную комнату принесёнными кроватями, сундуками и верстаками, сохраняя проходы, двери и лестницы свободными.",
  "Use a block, wait for a powered button to release, or set a repeater's delay and a comparator's mode.": "Взаимодействовать с блоком, дождаться отпускания нажатой кнопки или настроить задержку повторителя и режим компаратора.",
  "Place torches to stop mob spawns.": "Расставить факелы, чтобы не спавнились мобы.",
  "Clear vegetation, snow and stray blocks, up to 256 cells per call.": "Убирает растительность, снег и лишние блоки — до 256 клеток за вызов.",
  "Prepare a bounded flat dirt or cobblestone foundation: clear cover, grade shallow dips, place the top layer and report the prepared surface.": "Подготовить ровный фундамент из земли или булыжника ограниченного размера: очистить покров, сгладить мелкие впадины, уложить верхний слой и один раз сообщить о готовой поверхности.",
  "Show a ghost preview of exactly the build and options you will authorize.":
    "Показать призрачный предпросмотр ровно той постройки и настроек, которые вы одобрите.",
  "Build from a generated or saved layout, build exactly the last preview with use_preview, or resume a started build with revised options.":
    "Построить по сгенерированной или сохранённой схеме, построить ровно последний предпросмотр через use_preview или продолжить начатую постройку с изменёнными настройками.",
  "Store a layout as JSON.": "Сохранить схему как JSON.",
  "List saved blueprints.": "Список сохранённых чертежей.",
  "Explain the blueprint format.": "Объяснить формат чертежа.",
  "Build an iron golem, snow golem or nether portal.": "Построить железного голема, снежного голема или портал в Незер.",
  "Dry-run a special structure.": "Пробный прогон особой постройки.",
  "Blueprint parser": "Разбор чертежей",
  "Palette, ops and ASCII layers; reports every error at once.": "Палитра, операции и ASCII-слои; сообщает обо всех ошибках сразу.",
  "Resumable builds": "Возобновляемые стройки",
  "Progress survives restarts.": "Прогресс переживает перезапуск.",
  "Progress survives restarts, and the notes are written in the background so a slow disk never stalls the game.": "Прогресс переживает перезапуск, а записи о нём делаются в фоне, поэтому медленный диск не подвешивает игру.",
  "Final check": "Финальная проверка",
  "A finished build is read back from the world before it counts, and a block the world changed is put back.": "Готовая постройка перечитывается из мира, прежде чем считаться готовой, а изменённый миром блок ставится обратно.",
  "Fake-player hands": "Руки фейкового игрока",
  "Respects world protection.": "Уважает защиту мира.",

  /* ---- Crafting ---- */
  "Crafting & Cooking": "Крафт и готовка",
  "Recursive crafting plans (depth up to 5), furnace jobs and enchanting-station work through real menus.": "Рекурсивные планы крафта (глубина до 5), работа с печами и станциями зачарования через настоящие меню.",
  "Craft an item, placing a table if needed.": "Скрафтить предмет, при необходимости поставив верстак.",
  "Look up how something is made.": "Узнать рецепт предмета.",
  "Smelt up to 256 items in one call; a long batch stays until its output is collected when the next plan step needs it.": "Переплавить до 256 предметов за один вызов; долгая партия остаётся у печи, пока не будет собрана, если результат нужен следующему шагу плана.",
  "Cook raw food.": "Приготовить сырую еду.",
  "Wait for and pick up the output of furnaces it loaded, or name the blocker.": "Дождаться и забрать готовое из загруженных им печей либо назвать помеху.",
  "Enchant an item and report the levels required and spent.": "Зачаровать предмет и сообщить, сколько уровней требовалось и сколько потрачено.",
  "Repair or combine at an anvil and report its cost.": "Починить или объединить предметы на наковальне и сообщить стоимость.",
  "Strip enchantments and report the XP collected.": "Снять зачарования и сообщить, сколько опыта получено.",
  "Brew potions and report what was used, carried or left in the stand.": "Сварить зелья и сообщить, что израсходовано, что взято и что осталось в стойке.",
  "Show the brewing steps without doing them.": "Показать шаги варки, ничего не делая.",
  "Craft planner": "Планировщик крафта",
  "Turns a goal item into ordered steps.": "Превращает целевой предмет в упорядоченные шаги.",
  "Station leases": "Аренда станций",
  "Remembers a table it placed for 600 ticks.": "Помнит поставленный верстак 600 тиков.",

  /* ---- Combat ---- */
  "Combat": "Бой",
  "Reflex combat ticked before everything else, with a single arbiter for movement, shields, bow, potions and retreat.": "Рефлекторный бой выполняется раньше всего; единый арбитр решает за движение, щит, лук, зелья и отступление.",
  "Attack a chosen mob.": "Атаковать выбранного моба.",
  "Attack a player (owner approval).": "Атаковать игрока (с согласия владельца).",
  "Fight the Ender Dragon and destroy its healing crystals.": "Сразиться с Драконом Края и уничтожить его лечебные кристаллы.",
  "Fight a live raid at a village and report a real victory.": "Отразить живой набег на деревню и сообщить о настоящей победе.",
  "Fight a trial spawner and collect the ejected trial key.": "Сразиться с испытательным спавнером и забрать выброшенный ключ испытания.",
  "Fight the nearest Wither and collect its Nether Star.": "Сразиться с ближайшим Иссушителем и забрать его Звезду Незера.",
  "Equip an elytra, launch with one firework and glide to safe landing coordinates.": "Надеть элитры, запуститься одной ракетой и спланировать к безопасным координатам посадки.",
  "Board an empty boat or minecart and ride to a destination.": "Сесть в пустую лодку или вагонетку и доехать до места назначения.",
  "Fill missing End portal frames with Eyes of Ender.": "Заполнить пустые рамки портала Края Очами Эндера.",
  "Open a trial vault with a matching carried key.": "Открыть хранилище испытаний подходящим ключом из инвентаря.",
  "Set a beacon effect and pay one payment item.": "Задать эффект маяка и заплатить один предмет оплаты.",
  "Travel to a remembered ocean monument, dive for an item and return to a safe exit.": "Добраться до запомненного океанского монумента, нырнуть за предметом и вернуться к безопасному выходу.",
  "Use an End gateway when present, reach a verified End city or ship, bring back loot and return to safe outer-island ground.": "Воспользоваться вратами Края, если они рядом, добраться до подтверждённого города или корабля Края, забрать добычу и вернуться на безопасную землю внешних островов.",
  "Self only, bodyguard, guard or avoid combat.": "Только себя, телохранитель, страж или избегать боя.",
  "Read the current style.": "Прочитать текущий стиль.",
  "Fighting style and retreat preference.": "Стиль боя и предпочтение отступления.",
  "Melee": "Ближний бой",
  "Turns before swinging, uses the weapon's reach and walks around cover.": "Перед ударом поворачивается к цели, использует дальность оружия и обходит препятствия.",
  "Shield timing": "Тайминг щита",
  "Raises on a draw or arrow, lowers to swing.": "Поднимает при натяжении лука или стреле, опускает для удара.",
  "Bow aim with lead": "Прицел с упреждением",
  "Bounded predictive aim.": "Ограниченное упреждающее прицеливание.",
  "Potion use": "Использование зелий",
  "Drinks the right potion at the right time.": "Пьёт нужное зелье в нужный момент.",
  "Weapon choice": "Выбор оружия",
  "Scores weapons by damage and reach, and uses one down to its last durability.":
    "Оценивает оружие по урону и дальности и использует его до последней прочности.",
  "Group pressure": "Давление группы",
  "Sidesteps away from a second attacker.": "Уходит в сторону от второго нападающего.",
  "Hostiles target it": "Враждебные цели",
  "Mobs treat it like a player.": "Мобы воспринимают его как игрока.",

  /* ---- Survival ---- */
  "Survival": "Выживание",
  "A vanilla-like hunger model, food rules you control, sleep, and fire handling. It keeps what it carries when it dies.": "Ванильная модель голода, ваши правила питания, сон и работа с огнём. После смерти он сохраняет то, что нёс.",
  "Eat suitable food.": "Съесть подходящую еду.",
  "Gather food.": "Добыть еду.",
  "Allow an item as food.": "Разрешить предмет как еду.",
  "Never eat an item.": "Никогда не есть предмет.",
  "Forget a food rule.": "Забыть правило питания.",
  "Show food rules.": "Показать правила питания.",
  "Sleep in a bed at night.": "Спать в кровати ночью.",
  "Put fires out and verify the same burning mob.": "Тушить огонь и проверять, что выбранное существо погасло.",
  "Hunger model": "Модель голода",
  "Food, saturation, exhaustion, regeneration, starvation.": "Еда, насыщение, истощение, регенерация, голодание.",
  "Fire reflex": "Рефлекс на огонь",
  "Reacts to nearby flames automatically.": "Автоматически реагирует на огонь рядом.",
  "Self-care reflex": "Рефлекс самопомощи",
  "Spends its own water bucket, milk, golden apples and potions to stay alive.": "Тратит своё ведро воды, молоко, золотые яблоки и зелья, чтобы выжить.",
  "Death and respawn": "Смерть и возрождение",
  "Inventory and queue return with the new body.": "Инвентарь и очередь возвращаются с новым телом.",

  /* ---- Farming ---- */
  "Farming & Animals": "Ферма и животные",
  "Plans a field, plants, tends and harvests; works with animals and fishing.": "Планирует поле, сажает, ухаживает и собирает урожай; работает с животными и рыбалкой.",
  "Plant and harvest a whole field in one pass.": "За один проход засеять и собрать целое поле.",
  "Obtain seeds and a hoe, find a viable irrigated plot, till it and plant a new food farm.": "Добыть семена и мотыгу, найти подходящий орошаемый участок, вспахать его и засеять новую продовольственную ферму.",
  "Preview what a farm would need.": "Показать, что понадобится ферме.",
  "Keep an existing farm going.": "Поддерживать существующую ферму.",
  "Speed up growth.": "Ускорить рост.",
  "Breed a species.": "Развести вид.",
  "Shear sheep.": "Остричь овец.",
  "Milk up to 16 cows in one call.": "Подоить до 16 коров за один вызов.",
  "Tame an animal.": "Приручить животное.",
  "Lead animals, report blocked routes and respect protected fences.": "Вести животных, сообщать о непроходимом пути и учитывать защиту забора.",
  "Collect honey.": "Собрать мёд.",
  "Go fishing.": "Пойти на рыбалку.",
  "Farm planner": "Планировщик фермы",
  "Cells, soil, crops, food need.": "Клетки, почва, культуры, потребность в еде.",
  "Re-plans on mismatch": "Перепланирование при расхождении",
  "Adjusts when the world differs from the plan.": "Подстраивается, если мир отличается от плана.",

  /* ---- Inventory ---- */
  "Inventory & Storage": "Инвентарь и хранилища",
  "A 27-slot inventory plus six gear slots, shared container logic, and a bounded memory of containers the companion has opened.": "Инвентарь на 27 слотов, шесть слотов снаряжения, общая логика контейнеров и ограниченная память о контейнерах, которые компаньон открывал.",
  "List carried items, equipment and experience.": "Показать содержимое инвентаря, экипировку и опыт.",
  "Open the inventory view.": "Открыть окно инвентаря.",
  "Equip gear.": "Надеть снаряжение.",
  "Hand items to a player.": "Передать предметы игроку.",
  "Hand items to a player, and finish work the owner asked for without asking again.": "Передать предметы игроку и завершить работу, которую просил владелец, не переспрашивая.",
  "Hand items to a player from what the companion carries; strict orders can reserve the companion's share and wait for a safe handover.": "Передать предметы игроку из того, что компаньон несёт с собой; строгий заказ может сохранить долю компаньона и дождаться безопасной передачи.",
  "Drop items.": "Выбросить предметы.",
  "Throw an item.": "Бросить предмет.",
  "Store up to two stacks in one call.": "Положить до двух стаков за один вызов.",
  "Take items out of a container.": "Достать предметы из контейнера.",
  "Look inside a container.": "Заглянуть в контейнер.",
  "Look through the nearby chests not opened in the last five minutes.": "Обойти ближайшие сундуки, которые не открывал последние пять минут.",
  "Deposit into the nearest storage.": "Сложить в ближайшее хранилище.",
  "Report where an item is stored, separating containers checked now from ones only remembered.": "Сообщить, где хранится предмет, отделяя контейнеры, проверенные сейчас, от тех, что лишь запомнены.",
  "Move a known quantity between two containers in one call, delivering only what it withdrew.": "Перенести известное количество между двумя контейнерами за один вызов, доставляя только то, что забрал.",
  "Equipment picker": "Выбор снаряжения",
  "Armor and weapon loadout.": "Набор брони и оружия.",
  "Owner-only window": "Окно только для владельца",
  "Within 8 blocks, same dimension.": "В пределах 8 блоков, то же измерение.",

  /* ---- Acquisition ---- */
  "Resource Acquisition": "Добыча ресурсов",
  "Ask for an item and it works out how: inventory, chests, craft, smelt, mine, hunt, harvest, shear, milk or explore.": "Попросите предмет, и он сам решит как: инвентарь, сундуки, крафт, плавка, добыча, охота, урожай, стрижка, дойка или разведка.",
  "Get an item by any means, using the room left in the stacks it already carries and opening a real chest when the bag is full; wood is felled as whole trees, and two trees in a row giving nothing switch to mining the reachable logs; when equivalent sources are refused the same way it stops and names that blocker; a plan that nothing has invalidated since the last step is reused instead of searched again, and the log line says what each pass cost.":
    "Получить предмет любым способом, используя свободное место в уже переносимых стопках и открывая настоящий сундук, когда сумка полна; древесину добывает, свалив деревья целиком, а если два дерева подряд ничего не дали, переходит к добыче доступных брёвен; если разные источники раз за разом упираются в один и тот же отказ, останавливается и называет эту помеху. План, который с прошлого шага ничего не потерял, берётся заново, а не ищется с нуля, и строка лога говорит, во что обошёлся каждый просчёт.",
  "Gather every material for a set of items once, then craft them all; accepts the item/count aliases; mines a mineable item instead of crafting it from a rarer one; wood is felled as whole trees.":
    "Собрать все материалы для набора предметов один раз, а потом создать их все; принимает псевдонимы item/count; добывает предмет, который можно добыть, вместо крафта из более редкого; древесину добывает, свалив деревья целиком.",
  "Gather shared materials once for a set of items, then craft them all; accepts item/count aliases; draws each material from the best sources it can reach and splits the amount across several when one cannot cover it; mines a mineable item instead of crafting it from a rarer one; wood is felled as whole trees; the chosen material's plan is handed to the gather it starts, so an unchanged world is not planned twice.":
    "Один раз собрать общие материалы для набора предметов, а затем создать их все; принимает псевдонимы item/count; каждый материал берёт из лучших доступных источников и при нехватке одного делит количество между несколькими; добывает доступный материал вместо крафта из более редкого; древесину добывает, свалив деревья целиком. Выбранный план материала передаётся запускаемой добыче, так что неизменившийся мир не просчитывается дважды.",
  "Show the plan without doing it, under the same search scope the queued work will run; a search it cannot verify yet is labeled.":
    "Показать план, не выполняя его, в том же радиусе поиска, с которым пойдёт поставленная работа; поиск, который ещё нельзя проверить, так и помечается.",
  "Explore to find a resource when nothing is visible or remembered; read-only questions use find_blocks or known_resources.": "Отправиться на поиск ресурса, когда рядом ничего не видно и не запомнено; для вопроса без похода есть find_blocks и known_resources.",
  "What it already knows about.": "Что ему уже известно.",
  "Show up to three remembered resource sites with their age and uncertainty, and say whether the source list is complete or was cut by the recipe depth or work limit.": "Показать до трёх запомненных мест с ресурсами, их возраст и неопределённость, а также сказать, полон ли список источников или его обрезал предел глубины рецептов либо предел работы.",
  "Prioritizes verified approaches, usable tools and lower estimated trip cost.": "Сначала выбирает проверенный подход, подходящий инструмент и меньшую расчётную стоимость пути.",
  "Checks a route and support reserve before automatic descent.": "Проверяет путь и запас опорных блоков перед автоматическим спуском.",
  "Reports carried, delivered and remaining item counts separately.": "Отдельно сообщает, сколько предметов осталось у компаньона, передано владельцу и не хватает.",
  "Give it a hint where to look.": "Подсказать, где искать.",
  "Resolve a search target.": "Определить цель поиска.",
  "Find a village, fortress or stronghold by markers.": "Найти деревню, крепость или твердыню по маркерам.",
  "Travel to a verified structure instance.": "Дойти до проверенного экземпляра структуры.",
  "Obtain planner": "Планировщик добычи",
  "Local ingredient first": "Сначала то, что рядом",
  "Depth up to 8, fourteen step kinds.": "Глубина до 8, четырнадцать видов шагов.",
  "Distance vision": "Дальнее зрение",
  "Scans where the companion looks, remembers exposed resources and recent creature sightings, and works alongside the nearby sweeps.":
    "Компаньон осматривает пространство перед собой, запоминает открытые ресурсы и недавно замеченных существ. Дальний обзор дополняет поиск поблизости.",
  "Frontier search": "Поиск по границе",
  "Biome edges, water, hazards and trails.": "Границы биомов, вода, опасности и следы.",
  "Grounded search targets": "Цели поиска на земле",
  "A search candidate is walked to the ground of its own column before anything is measured, so a marker is never left in the air or buried inside a hill and the search looks at the terrain the companion can stand on.":
    "Точка поиска сначала опускается на землю своего столбца, и только потом что-то измеряется: метка больше не висит в воздухе и не прячется внутри холма, а поиск смотрит на рельеф, по которому компаньон действительно может идти.",
  "Depth-aware search": "Поиск с учётом глубины",
  "When searching for deep ore, the companion favors routes that descend and avoids revisiting stances along the way.":
    "В поисках глубоко залегающей руды компаньон выбирает путь вниз и старается не возвращаться в уже пройденные точки.",
  "Deep-search supplies": "Снаряжение для глубокого поиска",
  "Before digging for unknown deep ore, the companion can make a stone sword and torches from local supplies.":
    "Перед поиском глубоко залегающей руды компаньон может изготовить каменный меч и факелы из доступных поблизости материалов.",
  "Straight stair": "Прямая лестница",
  "A carved stair keeps the direction it started and never digs out the floor under a step it already left, so the tunnel is straight and the way back stays walkable.":
    "Вырубленная лестница держит выбранное направление и не выкапывает пол под уже пройденной ступенью, поэтому проход остаётся прямым, а путь назад — проходимым.",
  "Search budget": "Бюджет поиска",
  "Departure check": "Проверка перед выходом",
  "A trip away is judged by its stage before it starts: food and free room (food in the bag counts), a pickaxe with enough life in total across the bag, main hand and offhand (spare stone pickaxes add up), and fire resistance or water breathing for the Nether and the ocean. A carried bow without arrows is simply put away, and torches are never required: a deep mine goes ahead without them, and carried torches only light the way. Missing gear is named in one sentence, and the bag's better armor is put on first. A short local search asks for less food. An automatic search takes a known cave instead of a mine the carried pickaxe cannot finish.":
    "Выход проверяется по цели похода ещё до старта: еда и свободное место (еда в сумке считается), кирка с запасом прочности суммарно по сумке, главной и левой руке (запасные каменные кирки складываются), огнестойкость для Нижнего мира и подводное дыхание для океана. Лук без стрел просто убирается, а факелы не обязательны: глубокая шахта начинается и без них, а взятые факелы лишь освещают путь. Чего не хватает, сказано одной фразой, а лучшая броня из сумки надевается заранее. Короткий местный поиск требует меньше еды. Автоматический поход выбирает известную пещеру вместо шахты, которую не осилит взятая кирка.",
  "Gives up sensibly; a restart resumes the same trip with the budget it already spent.":
    "Вовремя сдаётся; после перезапуска тот же поход продолжается с уже потраченным бюджетом.",

  /* ---- Trading ---- */
  "Trading": "Торговля",
  "Villager and piglin trading with a pure policy and an authority check on spending.": "Торговля с жителями и пиглинами: чистая политика и проверка полномочий на траты.",
  "Locate villagers.": "Найти жителей.",
  "Read a trader's offers.": "Прочитать предложения торговца.",
  "Re-check offers.": "Перепроверить предложения.",
  "Wait until stock returns.": "Ждать пополнения запасов.",
  "List remembered trades.": "Список запомненных сделок.",
  "Plan a trade.": "Спланировать сделку.",
  "Execute a trade.": "Совершить сделку.",
  "Level a villager up.": "Прокачать жителя.",
  "Barter with piglins.": "Обмен с пиглинами.",
  "Spend authority": "Право тратить",
  "Ephemeral spending rights are revalidated, and only your own plain instruction to buy, sell or barter opens one: a question, a refusal, a hypothetical or a quoted line never does.": "Временные права на траты перепроверяются, и открыть их может только ваша прямая просьба купить, продать или обменять: вопрос, отказ, предположение или цитата — никогда.",
  "Idle refresh": "Обновление в простое",
  "Server refreshes traders while idle.": "Сервер обновляет торговцев в простое.",

  /* ---- Body ---- */
  "Body & Interaction": "Тело и взаимодействие",
  "Expression and contact: looking, gesturing, sitting, riding and using entities.": "Выразительность и контакт: взгляд, жесты, сидение, верховая езда и использование сущностей.",
  "Look at a target.": "Посмотреть на цель.",
  "Point at something.": "Указать на что-либо.",
  "Turn the body.": "Повернуть тело.",
  "Sneak.": "Красться.",
  "Play an emote.": "Показать эмоцию.",
  "Sit down.": "Сесть.",
  "Stand up.": "Встать.",
  "Wait some ticks.": "Подождать несколько тиков.",
  "Swap main and off hand.": "Поменять руки.",
  "Use an entity.": "Взаимодействовать с сущностью.",
  "Fill a bucket from a water source or pour it into a prepared field cell.": "Набрать воду в ведро из источника или вылить её в подготовленную клетку поля.",
  "Ride a mount.": "Сесть верхом.",
  "Get off.": "Слезть.",
  "What to do when idle.": "Что делать в простое.",
  "Single facing policy": "Единая политика поворота",
  "One writer for body yaw, head and pitch.": "Один источник для поворота тела, головы и наклона.",

  /* ---- Creative ---- */
  "Creative Mode": "Творческий режим",
  "Gated abilities for creative worlds. The owner decides; the mode revision is checked on every action.": "Закрытые способности для творческих миров. Решает владелец; ревизия режима проверяется при каждом действии.",
  "Spawn items (creative).": "Создать предметы (творческий).",
  "Fly to a point (creative).": "Полететь в точку (творческий).",
  "Run a command from the allowlist.": "Выполнить команду из белого списка.",
  "Command allowlist": "Белый список команд",
  "Only vetted commands run.": "Выполняются только проверенные команды.",
  "Owner-gated": "Доступ владельца",
  "Initiator and mode revision are checked.": "Проверяются инициатор и ревизия режима.",
  "Bounded counts": "Ограниченные количества",
  "Safe arithmetic for item requests.": "Безопасная арифметика для запросов предметов.",

  /* ---- Planning ---- */
  "Goals & Planning": "Цели и планирование",
  "The cognitive layer above the task queue: goals, a conditional plan queue, and free time when nobody is giving orders.": "Когнитивный слой над очередью задач: цели, условная очередь планов и свободное время, когда никто не отдаёт приказов.",
  "Set the main goal (owner); it keeps the owner's order and warns when the criteria miss a requested item, quantity or build part.": "Поставить главную цель (владелец); она хранит исходный приказ и предупреждает, если критерии пропускают нужный предмет, количество или часть постройки.",
  "Update progress.": "Обновить прогресс.",
  "Close a goal only when the order is covered and every criterion has a check; record why it was abandoned.": "Завершить цель можно только когда приказ покрыт и у каждого критерия есть проверка; причина отказа записывается.",
  "Queue a plan and optionally link it to the owner goal it serves; a plan that omits a requested delivery or build part is refused.": "Поставить план в очередь и при необходимости связать его с целью владельца; план, пропускающий нужную передачу или часть постройки, отклоняется.",
  "Show the queue.": "Показать очередь.",
  "Edit queued steps.": "Изменить шаги в очереди.",
  "Explain plan syntax.": "Объяснить синтаксис плана.",
  "Dry-run a plan.": "Пробный прогон плана.",
  "Unlock a tool group for this turn.": "Открыть группу инструментов на этот ход.",
  "Ask the planner to draft a plan; show_only shows it without starting.": "Попросить планировщика составить план; show_only показывает его, не запуская.",
  "Stop everything.": "Остановить всё.",
  "Begin free time.": "Начать свободное время.",
  "End it.": "Закончить его.",
  "Pick what to do in free time.": "Выбрать занятие на свободное время.",
  "LLM planner": "Планировщик LLM",
  "Plan first, then approve": "Сначала план, потом согласие",
  "Ask for a plan without starting it: the steps are measured against your order before you see them, so an incomplete plan is refused with what it leaves out instead of being offered as ready; a complete one is shown, nothing is queued, and only an exact go-ahead starts the plan that was shown.": "Попросите план, не начиная работу: шаги показываются, ничего не ставится в очередь, и только точное «давай» запускает показанный план.",
  "Preliminary planning for complex orders; recovery for troubled plans, unmet goals and free time. It reads the recent conversation, the memory a reply would see and what you point at, so a follow-up like \"the second one\" is planned from evidence or answered with one question instead of guessed. A repair of a plan that already started is asked for flat steps, the shape its replacement accepts. It plans one bounded stage at a time: the reply names that stage's objective and its live done-check, or gives a typed blocker instead of guessing. The model handles each player message without word lists: it can answer, ask a question, unlock a tool family with request_tools or call request_plan for a drafted plan.": "Предварительное планирование сложных приказов; восстановление сорванных планов, недостигнутых целей и свободного времени. Он читает недавний разговор, память, которую увидел бы ответ, и то, на что вы смотрите, поэтому уточнение вроде «второй вариант» планируется по этим свидетельствам или встречает один вопрос вместо догадки. Ремонт уже начатого плана просят плоскими шагами — той формой, которую принимает замена. Он планирует по одному ограниченному этапу за раз: в ответе названы цель этапа и её живая проверка либо типизированный блокер вместо догадки. Модель сама обрабатывает каждое сообщение игрока без списков слов: она может ответить, задать вопрос, открыть группу инструментов через request_tools или вызвать request_plan для готового плана.",
  "Conditional plans": "Условные планы",
  "If, repeat and guards over world facts.": "Условия, повторы и охранные условия по фактам мира.",
  "Outcome checker": "Проверка результата",
  "Compares before and after snapshots.": "Сравнивает снимки до и после.",
  "Order coverage": "Покрытие приказа",
  "One admission rule for the planner and queue_add: both measure the goal's or the request's real order along the plan's executable branches, and a plan that omits a requested delivery or would leave too few of the items you asked to keep is refused before a job starts; a build is admitted only with a build step and proved where that step places it, in the world the companion builds it, so the same XYZ in another dimension proves nothing; the place and its world stay with the goal after the plan ends. When part of the order is already proved, admission measures only what is still owed, so a recovery plan for the missing item is accepted instead of demanding the completed delivery again. An item's share belongs to the action that names it: in one line that both brings items to you and gathers others, a resource the companion was only told to mine is not measured as a hand-over.": "Единое правило допуска для планировщика и queue_add: оба измеряют настоящий заказ цели или запроса по исполняемым ветвям плана, и план, который упускает запрошенную выдачу или оставляет меньше предметов, чем вы просили сохранить, отклоняется до запуска задачи; постройка допускается только с шагом строительства и доказывается там, где этот шаг её ставит, в мире, где компаньон её строит, поэтому те же координаты в другом измерении ничего не доказывают; место и его мир остаются за целью после окончания плана. Когда часть заказа уже доказана, допуск измеряет только то, что ещё должны, поэтому план восстановления для недостающего предмета принимается, а не требует повторить уже выполненную выдачу. Доля предмета относится к тому действию, которое его называет: в одной строке, где что-то несут вам, а что-то собирают, ресурс, который компаньону велели только добыть, не измеряется как выдача.",
  "Recovery advisor": "Советник по восстановлению",
  "Classifies a failure and suggests a new remedy.": "Классифицирует сбой и предлагает новое средство.",
  "Quiet outcomes": "Тихие итоги",
  "Learns without narrating repeated status.": "Обучается без повторных сообщений о ходе работы.",
  "Speech gate": "Речевой фильтр",
  "Routine status stays quiet. Player questions receive answers.": "Обычные статусы остаются в журнале. На вопросы игрока есть ответы.",

  /* ---- Memory ---- */
  "Memory & Trust": "Память и доверие",
  "Per-owner memory with strict visibility: guests only see facts about themselves, and trust changes need the owner's confirmation.": "Память по владельцам со строгой видимостью: гости видят только факты о себе, а смена доверия требует подтверждения владельца.",
  "Read your recent activity log (owner only).": "Прочитать свой недавний журнал действий (только владелец).",
  "Search the durable log files by level, category, event, turn, task, trace, execution or request (owner only).": "Искать в файлах логов по уровню, категории, событию, ходу, задаче, трассе, исполнению или запросу (только владелец).",
  "Read recent conversations with a player.": "Прочитать недавние разговоры с игроком.",
  "See facts with ids and how full each book is.": "Факты с id и заполненность каждой книги.",
  "Merge duplicate or stale facts safely, dry run first (owner only).": "Безопасно слить дубликаты или устаревшие факты, сначала пробный запуск (только владелец).",
  "Talk to a named nearby teammate and ask a question when a reply is useful.": "Обратиться к товарищу поблизости по имени и задать вопрос, когда нужен ответ.",
  "Pass an exact item or a small mixed bundle of carried items to a teammate in one trip through real drops and pickups.": "Передать точный предмет или небольшой набор предметов из сумки товарищу за один подход через настоящий бросок и подбор.",
  "Swap exact stacks or mixed bundles with a teammate in one trip; both directions are validated first, then both toss and pick up.": "Обменяться с напарником точными стопками или наборами за один подход; сначала проверяются оба направления, затем оба бросают и подбирают.",
  "Pick up exact drops left behind by an earlier handoff after a partial pickup or full bag.": "Подобрать точные выпавшие предметы, оставшиеся от прошлой передачи после частичного подбора или полной сумки.",
  "As the leader, commission one shared objective of independent or prerequisite-linked branches for base development or other multi-part work; stock is reserved up front and each branch runs on a teammate's normal queue.": "Как лидер, поручить одну общую задачу из независимых или связанных по зависимости веток для развития базы или другой многочастной работы; запас резервируется заранее, и каждая ветка идёт через обычную очередь товарища.",
  "Ask a named teammate for carried surplus or a mixed bundle; the donor walks over and tosses the items, and the requester must pick them up. deliver_to relays only the received amount to the owner or another teammate as one order.": "Попросить названного напарника отдать излишек или набор предметов; даритель подходит и бросает их, а проситель должен подобрать. deliver_to поручает доставить только полученное владельцу или другому напарнику одним заказом.",
  "Ask the whole crew to stay quiet or chat again.": "Попросить всю команду помолчать или снова общаться.",
  "Drop a manner the owner dislikes and never drift back into it (owner only).": "Убрать манеру, которая не нравится владельцу, и не возвращаться к ней (только владелец).",
  "Conversation transcript": "Запись разговоров",
  "Both sides of every chat with the audience it was meant for, redacted, capped by count and age; a line past the age limit drops from every view and the next save. A recreated companion restores a bounded rolling summary of older delivered exchanges plus recent lines of the same audience class, sized by the model's context window, and the live history trims whole exchanges to the same budget. A line a companion answered is tagged with that companion, so a private exchange with one is never restored into a sibling's prompt.": "Обе стороны каждого разговора с аудиторией, для которой он был предназначен, секреты скрыты, ограничено по числу и возрасту; реплика старше срока исчезает из всех видов и из следующего сохранения. Пересозданный компаньон восстанавливает сжатую сводку более ранних произнесённых обменов и последние реплики того же класса аудитории, рассчитанные по окну контекста модели, а живая история обрезает целые обмены под тот же бюджет. Реплика, которую услышал один компаньон, помечается им, поэтому личный разговор с одним никогда не восстанавливается в подсказке его брата.",
  "One primary and three background goals, lessons, replan budget, the owner order each one answers, the companion whose queue holds its plan, and the bounded current stage whose live done-check advances it only when the world confirms.": "Одна главная и три фоновые цели, уроки, бюджет перепланирования, исходный приказ владельца, компаньон, в чьей очереди стоит план цели, и ограниченный текущий этап, который продвигается только после подтверждения живой проверкой мира.",
  "Verified receipts|Bounded per-item proofs of finished work, tagged with their goal and plan; a handover stays history, while a carried count is rechecked against the inventory before a plan cites it.": "Подтверждённые квитанции|Ограниченные доказательства по каждому предмету о выполненной работе, помеченные своей целью и планом; передача остаётся историей, а подсчёт на руках заново сверяется с инвентарём, прежде чем план на него сошлётся.",
  "Delivery receipts|The bounded hand-over ledger records what left the companion, the stock the owner already had, and what they later picked up. It is saved with the body, so a live goal keeps its proof across a reload, and an old hand-over stays provable past a backlog of newer stacks until the goal that named it ends.": "Квитанции передач|Ограниченный журнал передач хранит, что ушло от компаньона, какой запас уже был у владельца и что он потом подобрал. Журнал сохраняется вместе с телом, поэтому живая цель не теряет доказательство после перезагрузки, а старая передача остаётся доказуемой даже за ворохом новых, пока цель, которая её назвала, не завершится.",
  "Store a fact.": "Запомнить факт.",
  "List the owner's skills with ids, versions and on/off state.":
    "Показать навыки владельца: идентификаторы, версии и включённость.",
  "Read the skill-authoring checklist and its limits.":
    "Прочитать памятку по написанию навыков и её ограничения.",
  "Read facts back.": "Вспомнить факты.",
  "Delete a fact.": "Удалить факт.",
  "Raise a player to trusted (needs confirmation).": "Сделать игрока доверенным (нужно подтверждение).",
  "Send bounded help to its owner with accept and decline actions.": "Отправить владельцу запрос помощи с действиями принятия и отказа.",
  "Accept the named help only.": "Принять только названную помощь.",
  "Decline with no transfer.": "Отклонить без передачи.",
  "Offer an exact item or mixed bundle to another owner's companion; after both owners accept the giver walks to the receiver's live position.": "Предложить точный предмет или небольшой набор предметов компаньону другого владельца; после согласия обоих владельцев отдающий компаньон подойдёт к получателю.",
  "Send the giving companion to the receiving companion's live position to place the exact offered bundle; the other walks over and picks it up with per-item receipts.": "Отправить отдающего компаньона к получателю, чтобы тот положил оговорённый набор на землю; второй подойдёт и подберёт его с квитанцией по каждому предмету.",
  "Ask the planner to repair one stalled plan.": "Попросить планировщика починить один застрявший план.",
  "Lower trust.": "Понизить доверие.",
  "Rename the companion.": "Переименовать компаньона.",
  "Send one short crew message to a named teammate; it is crew talk, not an owner order.":
    "Отправить короткое сообщение названному напарнику; это разговор экипажа, а не приказ владельца.",
  "As the leader, hand one queueable task to any live same-owner teammate in your dimension, not only one in earshot; when the owner gives multi-part work or asks to develop the base, split the independent parts across idle teammates, one teammate per step so each starts after its order, and keep your own share.":
    "Как лидер, передать одну очередную задачу любому живому напарнику вашего владельца в вашем измерении, а не только в пределах слышимости; когда владелец даёт многочастную работу или просит развивать базу, разделить независимые части между свободными напарниками — по одному напарнику за шаг, чтобы каждый начинал после своего приказа — оставив свою долю себе.",
  "Show the crew, the active team plan and each worker's verified receipts.":
    "Показать экипаж, активный командный план и проверенные квитанции каждого работника.",
  "A leader keeps the crew working: it always has the crew tools on a work order, can hand a task to any live same-owner teammate in its dimension, not only one in earshot, and while it works on a free-time development milestone, idle same-dimension siblings immediately get their own unclaimed milestones. When the leader queues a simple owner-delivery acquisition plan (obtain items plus give them to you), idle companions in the same dimension take their own shares and hand their part to you, while the leader keeps its share and retained stock. Each job carries a bounded token in the queue save, so a reload still groups and stops the plan. team_status reads it, and a leader or crew stop cancels only that plan's jobs.":
    "Лидер держит экипаж в работе: на рабочем приказе ему всегда доступны командные инструменты, он может передать задачу любому живому напарнику своего владельца в своём измерении, а не только в пределах слышимости, а пока он развивает базу в свободное время, свободные напарники в том же измерении сразу получают собственные незанятые цели. Когда лидер ставит в очередь простой план добычи с передачей владельцу (добыть предметы и отдать их вам), свободные компаньоны в том же измерении берут свои доли и отдают свою часть вам, а лидер оставляет свою долю и удерживаемый запас. Каждое задание несёт ограниченный токен в сохранении очереди, поэтому после перезагрузки план всё ещё группируется и останавливается. team_status читает его, а остановка лидера или экипажа отменяет только задания этого плана.",
  "Make one of the owner's companions the leader; omit the name to make the speaking companion the leader. The owner's crew and legacy owner commands resolve to it.":
    "Сделать одного из компаньонов владельца главным; без имени главным становится тот, кто слышит приказ. К нему обращаются приказы экипажу и старые команды владельца.",
  "The first created companion leads by default. /friendai leader <name>, the Make leader button, the set_leader tool or saying \"now you are the leader\" hands the role to another companion; the star moves in the strip and the choice is saved with the roster, so it survives a reload.":
    "По умолчанию главный — первый созданный компаньон. Команда /friendai leader <имя>, кнопка «Сделать главным», инструмент set_leader или фраза «теперь ты главный» передают роль другому компаньону; звезда в полосе переезжает, а выбор сохраняется вместе со списком и переживает перезапуск.",
  "Load an instruction skill once.": "Один раз загрузить инструктивный навык.",
  "Propose a skill after a finished goal.": "Предложить навык после завершённой цели.",
  "Access levels": "Уровни доступа",
  "GUEST < TRUSTED < OWNER on every tool.": "GUEST < TRUSTED < OWNER для каждого инструмента.",
  "Language learning": "Изучение языка",
  "Learns your language after a few samples.": "Определяет ваш язык после нескольких фраз.",
  "Skills advise only": "Навыки лишь советуют",
  "They never change permissions.": "Они никогда не меняют права.",
  "Opt-in retrieval": "Выборка по запросу",
  "Default off; caller-visible facts selected by a local word match within a bounded budget, and only when a word actually relates to the line.":
    "По умолчанию выключено; видимые собеседнику факты отбираются локальным совпадением слов в пределах ограниченного бюджета и только когда слово действительно относится к реплике.",

  /* ---- Places ---- */
  "Places": "Места",
  "A book of named places. Autonomous work never breaks inside your places and takes only from containers in one; dig sites it registered itself are work areas.": "Книга именованных мест. Автономная работа не ломает ничего внутри ваших мест и берёт только из контейнеров в них; выкопанные им самим места — рабочие.",
  "Save the current spot.": "Сохранить текущее место.",
  "Walk to a named place.": "Дойти до именованного места.",
  "Rename it.": "Переименовать его.",
  "Delete it.": "Удалить его.",
  "Look one up.": "Найти место.",
  "Auto registration": "Автозапись",
  "Notes beds, bases and farms.": "Запоминает кровати, базы и фермы.",
  "Place guard": "Защита мест",
  "Protects your places during free time; a farm it tends and its own dig sites are work areas.": "Бережёт ваши места в свободное время; ферма, за которой он ухаживает, и его собственные выкопанные места — рабочие.",
  "Mine box": "Границы шахты",
  "A remembered mine covers the blocks it dug, not the radius it searched.": "Запомненная шахта охватывает выкопанные блоки, а не радиус поиска.",
  "Shift reports": "Отчёты о сменах",
  "New shift blockers go to the debug log.": "Новые препятствия самостоятельной работы записываются в журнал.",
  "Same dimension": "То же измерение",
  "go_to_place never crosses dimensions.": "go_to_place никогда не пересекает измерения.",
  "Pathfind to coordinates, or to where the owner stands; it never crosses dimensions.": "Идти к координатам или к тому месту, где стоит владелец; измерения никогда не пересекает.",
  "One world per order": "Один мир на приказ",
  "A walk keeps the world it was planned in; an owner-targeted walk refuses when the owner has moved to another dimension.": "Прогулка помнит мир, в котором её спланировали; если владелец ушёл в другое измерение, идти к нему она отказывается.",

  /* ---- Perception ---- */
  "Perception": "Восприятие",
  "Turns the world into prompt text: surroundings, threats, landmarks and what the owner is looking at.": "Превращает мир в текст промпта: окружение, угрозы, ориентиры и то, на что смотрит владелец.",
  "Describe the surroundings.": "Описать окружение.",
  "What the owner sees, holds and wears.": "Что владелец видит, держит и носит.",
  "One named speaker": "Один названный говорящий",
  "Relative references answer for the player who spoke; a speaker who left is reported offline rather than replaced by the owner.": "Относительные ссылки относятся к тому, кто говорил; ушедший говорящий считается офлайн, а не подменяется владельцем.",
  "Utterance referent": "Цель, на которую указали",
  "The block or entity a player pointed at when their chat or voice line was accepted is captured with the line, so a delayed answer still means that target; the live aim is shown beside it, and a mine order whose block changed is refused.": "Блок или сущность, на которые игрок указал в момент, когда его сообщение или голосовая фраза были приняты, сохраняются вместе с ней, поэтому запоздалый ответ всё ещё относится к той цели; текущий взгляд показан рядом, а заказ на добычу с изменившимся блоком отклоняется.",
  "Inspect one block.": "Осмотреть один блок.",
  "Survey a region.": "Обследовать область.",
  "Report depth, facing, light, health and hunger with the nearest visible ores, lava and water by relative direction.": "Сообщить глубину, направление взгляда, свет, здоровье и голод с ближайшими видимыми рудами, лавой и водой по относительному направлению.",
  "Brief radius 8": "Краткий радиус 8",
  "Cheap default perception.": "Дешёвое восприятие по умолчанию.",
  "Detailed radius 16": "Подробный радиус 16",
  "When more detail is needed.": "Когда нужно больше деталей.",
  "Owner focus": "Фокус владельца",
  "Where the owner stands and looks, what both hands hold and which armor they wear.": "Где владелец стоит и куда смотрит, что держит в обеих руках и какую броню носит.",
  "Teammates": "Напарники",
  "Your other loaded companions in the same dimension, nearest first and at most eight: name, distance and whether each is idle, working, paused or down. A sibling's own order and conversation never appear; another owner's companion, a slot with no body and a body in another dimension are not listed.": "Твои прочие загруженные спутники в том же измерении, сначала ближайшие, не больше восьми: имя, расстояние и занят ли каждый — без дела, в работе, на паузе или выведен из строя. Собственный приказ и беседа напарника не показываются; спутник чужого владельца, слот без тела и тело в другом измерении в список не входят.",
  "Landmarks and area map": "Ориентиры и карта района",
  "Relative directions and a compact map.": "Относительные направления и компактная карта.",

  /* ---- Chat ---- */
  "Chat & Addressing": "Чат и обращение",
  "Decides who is being spoken to and which companion hears it.": "Определяет, к кому обращаются и какой компаньон это слышит.",
  "Address detection": "Распознавание обращения",
  "Name or direct address.": "Имя или прямое обращение.",
  "Chosen audience": "Выбранная аудитория",
  "Typed chat is public in chat; speech is spoken nearby; push-to-talk is private to the speaker; a companion-initiated line is public chat spoken nearby. Private and public lines from one speaker never share a turn, and a public turn never sees a private line.":
    "Печатный чат публичен в чате; речь звучит рядом; push-to-talk личен для говорящего; реплика по инициативе компаньона — публичный чат, озвученный рядом. Личные и публичные реплики одного говорящего никогда не попадают в один ход, и публичный ход не видит личную реплику.",
  "Team address": "Обращение ко всей команде",
  "A typed or spoken line that opens with a crew address (\"everyone\", \"team\", \"all of you\", \"ребята\") is one team input: it reaches only your own companions in earshot. One body hearing it gets the order as its own; with several, a divisible tree-felling order is split across them — one acknowledgement, disjoint exact-target jobs, one verified report — while an order the build cannot divide keeps a typed refusal. A crew stop ends only that order's work. A name inside the line still wins.": "Напечатанная или произнесённая фраза, которая начинается с обращения ко всей команде (\"everyone\", \"team\", \"all of you\", \"ребята\"), считается единым командным вводом: она доходит только до твоих спутников в пределах слышимости. Если слышит одно тело, оно получает приказ как свой; если несколько, делимая лесозаготовительная работа распределяется между ними — одно подтверждение, непересекающиеся точные цели и один проверенный отчёт, — а приказ, который эта сборка делить не умеет, получает типизированный отказ. «Все стоп» останавливает только работу этого приказа. Имя внутри фразы по-прежнему важнее.",
  "Companion picker": "Выбор компаньона",
  "Crosshair, live conversation, or nearest eligible companion.": "Прицел, текущий разговор или ближайший доступный компаньон.",
  "Reply splitter": "Разбиение ответа",
  "Splits long replies into lines.": "Делит длинные ответы на строки.",
  "Trust confirmations": "Подтверждения доверия",
  "Owner confirms yes or no in chat.": "Владелец отвечает да или нет в чате.",
  "/friendai commands": "Команды /friendai",
  "summon, dismiss, stop, create, list, trust, memory, skills, reload; summon, stop and dismiss also take a companion name.": "summon, dismiss, stop, create, list, trust, memory, skills, reload; summon, stop и dismiss принимают ещё и имя компаньона.",
  "English and Russian": "Английский и русский",
  "Interface and intent vocabularies.": "Словари интерфейса и намерений.",

  /* ---- Voice in ---- */
  "Voice Input": "Голосовой ввод",
  "Push-to-talk speech recognition. Local audio never leaves the machine unless you pick a cloud provider.": "Распознавание речи по нажатию клавиши. Локальное аудио не покидает компьютер, если вы не выберете облачного провайдера.",
  "Push-to-talk": "Push-to-talk",
  "16 kHz, 16-bit, mono capture.": "Захват 16 кГц, 16 бит, моно.",
  "Local Whisper": "Локальный Whisper",
  "Wake word": "Слово-активатор",
  "Off by default; an explicitly armed local detector, with bounded pre-wake audio.": "Выключено по умолчанию; локальный детектор включается вручную, аудио до активации ограничено.",
  "Command outcome": "Результат команды",
  "A spoken command reports whether it reached the companion, and why not when it did not; an oversized one is refused, never shortened.": "Голосовая команда сообщает, дошла ли она до компаньона, и почему нет, если не дошла; слишком длинная отклоняется, а не обрезается.",
  "Command order": "Порядок команд",
  "Two commands spoken one after another both run, in the order you said them, even when the second finishes recognizing first; up to three wait, and a fourth is refused with a notice.": "Две команды, сказанные одна за другой, обе выполняются в том порядке, в котором вы их сказали, даже если вторая распознана раньше; ждать могут до трёх, а четвёртая отклоняется с уведомлением.",
  "tiny, base or small, size and SHA-256 checked.": "tiny, base или small, проверка размера и SHA-256.",
  "Parakeet V3": "Parakeet V3",
  "25 European languages, offline.": "25 европейских языков, офлайн.",
  "Nemotron 3.5": "Nemotron 3.5",
  "Streaming partials, 19 locales.": "Потоковые частичные расшифровки, 19 локалей.",
  "GigaAM v3": "GigaAM v3",
  "Russian with punctuation, offline.": "Русский с пунктуацией, офлайн.",
  "Verified bundles": "Проверенные наборы",
  "Pinned revision, size and SHA-256, atomic install.": "Закреплённая ревизия, размер и SHA-256, атомарная установка.",
  "OpenAI STT": "OpenAI STT",
  "Cloud recognition.": "Облачное распознавание.",
  "Groq STT": "Groq STT",
  "Yandex STT": "Yandex STT",
  "Key in headers": "Ключ в заголовках",
  "Keys never go in URLs or logs.": "Ключи не попадают в URL и логи.",

  /* ---- Voice out ---- */
  "Speech Output": "Озвучка ответов",
  "Replies can be spoken locally or through a cloud voice, panned and attenuated by where the companion is.": "Ответы озвучиваются локально или облачным голосом, с панорамой и затуханием по положению компаньона.",
  "Local Piper voices": "Локальные голоса Piper",
  "Five catalogued voices via sherpa-onnx.": "Пять голосов из каталога через sherpa-onnx.",
  "Streamed sentences": "Предложения потоком",
  "Ordered per stream and session, with one cut-off report.": "По порядку в потоке и сессии, с одним сообщением об обрыве.",
  "Early sentence": "Ранняя фраза",
  "Only ordinary conversation speaks its first safe sentence before the provider finishes; a claim about work waits for the tool result.": "Только обычный разговор озвучивает первую безопасную фразу до завершения ответа; утверждение о работе ждёт результата инструмента.",
  "Grounded reply": "Ответ по факту",
  "A reply that arrives with tool calls is spoken only after every call is accepted, so a refused order is answered by what really happened.": "Ответ, пришедший вместе с вызовом инструмента, звучит только после того, как принят каждый вызов, поэтому на отклонённый приказ отвечает то, что произошло на самом деле.",
  "One line per plan": "Одна строка на план",
  "A successful step inside a plan stays quiet; the plan's final result is what the owner hears.": "Успешный шаг внутри плана молчит; владелец слышит итог плана.",
  "OpenAI TTS": "OpenAI TTS",
  "Cloud speech.": "Облачная речь.",
  "ElevenLabs": "ElevenLabs",
  "Yandex SpeechKit": "Yandex SpeechKit",
  "Spatial audio": "Пространственный звук",
  "Voice chat": "Голосовой чат",
  "Optional: with Simple Voice Chat installed the voice plays through it from the companion, so Sound Physics Remastered can shape it, and the wake word listens to what you say in voice chat; without it the built-in output and microphone are used.": "Необязательно: с установленным Simple Voice Chat голос идёт через него от компаньона, поэтому Sound Physics Remastered может его обработать, а слово-пробуждение слушает то, что вы говорите в голосовой чат; без него используются встроенные вывод и микрофон.",
  "Equal-power pan and distance level.": "Панорама равной мощности и уровень по расстоянию.",
  "Stop speaking key": "Клавиша «замолчать»",
  "Cuts playback instantly.": "Мгновенно прерывает воспроизведение.",
  "Off by default": "Выключено по умолчанию",
  "Opt in from settings.": "Включается в настройках.",

  /* ---- Menu ---- */
  "Companion Menu": "Меню компаньона",
  "A tabbed control screen. The companion keeps working while it is open. The separate inventory view holds the companion until it closes.": "Экран управления с вкладками. Пока он открыт, компаньон продолжает работу. Отдельное окно инвентаря приостанавливает компаньона до закрытия.",
  "Show remembered drops from a death.": "Показать запомненные предметы, выпавшие после гибели.",
  "Return to collect recoverable drops.": "Вернуться за предметами, которые ещё можно подобрать.",
  "Clear a remembered death drop record.": "Удалить запись о предметах, выпавших после гибели.",
  "Update eligible parts of an existing plan.": "Изменить доступные для правки части существующего плана.",
  "Schedule a recurring plan.": "Запланировать повторяющийся план.",
  "Show scheduled routines.": "Показать запланированные распорядки.",
  "Remove a scheduled routine.": "Удалить запланированный распорядок.",
  "Hunger, food rules, sleep, fire handling and recovery of dropped inventory after death.": "Голод, правила питания, сон, тушение огня и возврат предметов, выпавших после гибели.",
  "The companion records its drops and can return for them.": "Компаньон запоминает, какие предметы выпали, и может вернуться за ними.",
  "Status, health, hunger, current task, and a first-person view of the selected companion.": "Статус, здоровье, голод, текущая задача и вид от первого лица выбранного компаньона.",
  "Toggles": "Переключатели",
  "Per-companion switches.": "Переключатели для компаньона.",
  "Tasks": "Задачи",
  "Queue and history.": "Очередь и история.",
  "Memory": "Память",
  "Browse and forget.": "Просмотр и удаление.",
  "Skills": "Навыки",
  "Instruction skills.": "Инструктивные навыки.",
  "Rename or forget places.": "Переименовать или забыть места.",
  "Map": "Карта",
  "Explored cells, sites and roads, never the full grid.": "Исследованные клетки, места и дороги; не вся карта.",
  "Plan controls": "Управление планом",
  "Pause, resume or defer the first plan from the menu.": "Пауза, продолжение или отсрочка первого плана из меню.",
  "Hold reason": "Причина простоя",
  "The Control tab says why nothing runs: your pause, owner away, your stop, or a temporary hold such as combat.": "Вкладка «Контроль» объясняет, почему ничего не выполняется: ваша пауза, хозяин не в игре, ваша остановка или временное удержание, например бой.",
  "While a turn waits on a provider, the Control tab names which one: preparing a plan, or waiting for the reply. Local work shows as thinking and an idle companion shows nothing.": "Пока ход ждёт провайдера, вкладка «Контроль» говорит, какого именно: готовится план или ожидается ответ. Локальная работа показывается как «думает», а свободный компаньон не показывает ничего.",
  "Appearance": "Внешний вид",
  "Name, a random bundled outfit color for each new companion, and custom skins.": "Имя, случайный цвет одежды у каждого нового компаньона и возможность загрузить свой скин.",
  "Traders": "Торговцы",
  "Known trades.": "Известные сделки.",
  "Log and Debug": "Лог и отладка",
  "Operator-only brain log with trace and execution prefixes, plus the incident bundle.":
    "Лог мозга только для операторов, с префиксами trace и execution, плюс пакет диагностики инцидента.",
  "Settings screen": "Экран настроек",
  "YACL, optional.": "YACL, необязательно.",

  /* ---- One turn ---- */
  "Player": "Игрок",
  "Types in chat or holds push-to-talk.": "Пишет в чат или удерживает push-to-talk.",
  "Voice STT": "Голос → текст",
  "Local Whisper or a cloud recogniser sends the transcript to the server. Exact orders work like chat: the owner's stop ends free time, the current task and the pending reply.":
    "Локальный Whisper или облачный распознаватель отправляет распознанный текст на сервер. Точные команды работают как в чате: «стоп» владельца завершает свободное время, текущую задачу и подготовку ответа.",
  "ChatRouter": "ChatRouter",
  "Detects whether the companion is addressed.": "Определяет, обращаются ли к компаньону.",
  "Routes a name or crew address first. Replies can stay with the current conversation or an open question, while aiming at another companion can start a new exchange. A crew greeting or question is answered in words. A per-member question invites up to three replies in turn, checking who can still hear it.": "Сначала обрабатывает имя или обращение к отряду. Ответы могут продолжить текущий разговор или закрыть открытый вопрос, а прицел на другом компаньоне позволяет начать новый разговор. На приветствие или вопрос к отряду отвечают словами. Если вопрос задан каждому, до трёх компаньонов отвечают по очереди, пока они остаются в пределах слышимости.",
  "Checks hearing, authorization, load and dimension. A new line can switch by crosshair or open with the nearest eligible companion after the last recipient goes out of earshot.": "Проверяет слышимость, права, загрузку и измерение. Для новой реплики прицел позволяет сменить собеседника. Если прежний собеседник больше не слышит, разговор можно начать с ближайшим доступным компаньоном.",
  "CompanionBrain": "CompanionBrain",
  "The per-owner agent loop. One principal per turn, cut where the owner switches between typing and talking so an older command is never reordered behind a newer line; late replies are dropped by a generation counter. Every started turn records exactly one outcome, and one that runs out of steps before finishing, or whose reply the provider cut at its output limit, tells the owner instead of stopping silently or acting on half an answer. A blocked job that fails three times without a new fact pauses the turn that carries it and asks the owner, instead of starting unrelated work. Every request is fitted into one conservative token budget, and a committed plan is acknowledged without a second round trip. A plan request that carries an acknowledgement replies before a slow planner returns and posts the plan result as a follow-up event. A recreated companion restores the last few delivered lines of the owner's conversation.": "Цикл агента для каждого владельца. Один принципал на ход; ход обрывается там, где владелец переходит с чата на голос или обратно, чтобы старая команда не оказывалась позже новой; запоздалые ответы отбрасывает счётчик поколений. Каждый начатый ход записывает ровно один исход, а ход, у которого кончились шаги или чей ответ провайдер обрезал на лимите вывода, говорит владельцу об этом, а не замолкает и не действует по половине ответа. Заблокированная работа, трижды сорвавшаяся без новых фактов, приостанавливает свой ход и спрашивает владельца, вместо того чтобы начинать постороннюю работу. Каждый запрос укладывается в один осторожный бюджет токенов, а принятый план подтверждается без второго обращения к модели. Запрос плана с подтверждением отвечает раньше, чем вернётся медленный планировщик, а результат плана приходит следующим событием. Пересозданный компаньон восстанавливает последние произнесённые реплики разговора владельца.",
  "TurnRouter": "TurnRouter",
  "Routes from typed signals and settings, never from the player's words: a failed plan is recovery, an event is event, and every player message starts with the bounded player catalogue. The model chooses to answer, clarify, call tools, unlock a tool family or call request_plan; PlanningPolicy plans only typed occasions and plannerMode=always.": "Маршрутизирует по типизированным сигналам и настройкам, а не по словам игрока: сорванный план — это восстановление, событие — это событие, а каждое сообщение игрока начинается с ограниченного набора инструментов. Модель сама решает: ответить, уточнить, вызвать инструмент, открыть семейство инструментов или вызвать request_plan; PlanningPolicy планирует только типизированные поводы и режим plannerMode=always.",
  "Planner": "Планировщик",
  "Ordinary orders with enough context can answer and queue in one request. Complex orders retain preliminary planning; troubled plans, unmet goals and free time also use the planner. It runs once before the model answers. Stop ends a draft's active request and retries. One deadline bounds the whole draft, retries included. agent.plannerMode sets when drafting runs: auto, off, or always for diagnosis.": "Обычные приказы с достаточным контекстом можно выполнить ответом и постановкой плана в очередь за один запрос. Сложные приказы по-прежнему используют предварительное планирование; сорванные планы, недостигнутые цели и свободное время тоже обращаются к планировщику. Планировщик вызывается один раз до ответа модели. Команда остановки отменяет запрос черновика и его повторы. Один срок охватывает весь черновик, включая повторы. agent.plannerMode задаёт режим планирования: auto, off или always для диагностики.",
  "PromptBuilder": "PromptBuilder",
  "Identity, memory, perception, skills and mission, cut to a character budget.": "Личность, память, восприятие, навыки и миссия, обрезанные по лимиту символов.",
  "Identity, memory, perception, skills and mission, cut to a character budget. The text a turn repeats is sent first as a cacheable prefix; what the world changes follows it.": "Личность, память, восприятие, навыки и миссия, обрезанные по лимиту символов. То, что повторяется из хода в ход, уходит первым как кэшируемый префикс, а изменчивое — следом.",
  "LLM gateway": "LLM-шлюз",
  "OpenAI chat and responses, Anthropic, Gemini, Ollama. Retries only retryable errors; the configured timeout covers streamed replies; keys stay in headers.": "OpenAI chat и responses, Anthropic, Gemini, Ollama. Повторяет только ошибки, которые можно повторить; заданный тайм-аут ограничивает ожидание потока; ключи остаются в заголовках.",
  "OpenAI chat and responses, Anthropic, Gemini, Ollama. Retries only retryable errors; one timeout covers the whole request, retries and fallback included, and stopping the companion cancels the live exchange so nothing is sent afterwards; keys stay in headers. A prompt's stable prefix is marked so the provider can cache it, and the cache tokens it reports are logged.": "OpenAI chat и responses, Anthropic, Gemini, Ollama. Повторяет только ошибки, которые можно повторить; один тайм-аут охватывает весь запрос вместе с повторами и запасным вызовом, а остановка компаньона отменяет текущий обмен, и после неё ничего не отправляется; ключи остаются в заголовках. Стабильный префикс запроса помечается для кэша провайдера, а токены из кэша попадают в журнал.",
  "ToolRegistry": "ToolRegistry",
  "Validates arguments and access. Never throws: bad input becomes an error result.": "Проверяет аргументы и доступ. Не бросает исключений: плохой ввод становится результатом-ошибкой.",
  "Speaker": "Озвучка",
  "Posts the chat line and sends the speech packet to the client for TTS.": "Отправляет строку в чат и пакет речи клиенту для TTS.",
  "Posts the chat line and sends the speech packet to the audience the turn chose: everyone for typed chat, nearby for speech, the speaker alone for push-to-talk.":
    "Отправляет строку в чат и пакет речи той аудитории, которую выбрал ход: всем для печатного чата, рядом для речи, только говорящему для push-to-talk.",
  "Task queue": "Очередь задач",
  "TaskRunner ticks one task at a time; guards, retries and plans live here. A blocked or finished plan carries the step that stopped and what it really measured into the next turn and the task panel. A repair prepared against an older queue is dropped when the work was reordered, reprioritised or reassigned in the meantime, and a full queue refuses the repair quietly: the step keeps waiting and its gathering starts once there is room, and the link between a step and its gathering survives a reload, so releasing or cancelling the step still reaches it. A step refused before it starts still leaves one history row and one model event, a few per scheduler step. Retry names the row the owner pressed, from the Overview button (the newest failed row) or from the Tasks tab (any row that is open): a failed job the queue still lists is retried in place with its saved checkpoint, an older row is replayed from this session's own record of it and is never swapped for the newest job, a success, a partly done step and an activation refusal are each refused with their own reason, and the answer is drawn under the row itself. A long history row opens in place with its blocker and next step first. A retry of a transfer or a furnace batch continues from the checkpoint its failed attempt saved, and a failed step with such a checkpoint stays in the queue until it is retried or removed, while an attempt that crashed without one waits for the owner instead of repeating a committed effect. What a reload or a retry may do without a saved step is declared where the tool is registered: a task that can spend, break, place or spawn something asks first, and a walk, a query, a search or a build that re-reads the live world starts over safely.":
    "TaskRunner тикает одну задачу за раз; здесь живут охранные условия, повторы и планы. Заблокированный или завершённый план несёт в следующий ход и в панель задач шаг, который остановился, и то, что он на самом деле успел сделать. Починка, подготовленная по старой очереди, отбрасывается, если работу успели переставить, изменить ей приоритет или передать другому исполнителю, а полная очередь молча отказывает в починке: шаг продолжает ждать, и сбор начнётся, как только освободится место, а связь шага с его сбором переживает перезагрузку, поэтому снятие паузы или отмена шага всё равно до него доходят. Шаг, отклонённый до запуска, всё равно оставляет строку истории и одно событие для модели — по нескольку за такт планировщика. «Ещё раз» называет именно ту строку, которую нажал хозяин, — кнопкой на вкладке «Обзор» (самая свежая упавшая строка) или прямо в строке на вкладке задач, где любую строку можно открыть: упавшая задача, которую очередь ещё держит, повторяется на месте со своей сохранённой точкой, старая строка проигрывается из собственной записи этой сессии и никогда не подменяется самой новой задачей, а успешная задача, частично выполненный шаг и отказ на запуске отклоняются каждый по своей причине, и ответ рисуется прямо под строкой. Длинная строка истории раскрывается на месте: сначала блокировщик, затем следующий шаг. Повтор переноса или партии в печи продолжается с контрольной точки, которую сохранила неудачная попытка; упавший шаг с такой точкой остаётся в очереди, пока его не повторят или уберут, а попытка, упавшая без неё, ждёт решения хозяина, вместо того чтобы повторить уже применённый эффект.",
  "Minecraft world": "Мир Minecraft",
  "Changes happen only on the server thread, through the fake player.": "Изменения происходят только в серверном потоке, через фейкового игрока.",
  "mic": "микрофон",
  "message": "сообщение",
  "text": "текст",
  "system + history": "система + история",
  "plan-worthy?": "нужен план?",
  "queue plan": "план в очередь",
  "tool calls": "вызовы инструментов",
  "reply text": "текст ответа",
  "start task": "запуск задачи",
  "act": "действие",
  "TaskFinished": "TaskFinished",
  "result facts": "факты результата",

  /* ---- Architecture ---- */
  "Client": "Клиент",
  "Renderer, screens, HUD, voice capture and speech output.": "Отрисовка, экраны, HUD, захват голоса и озвучка.",
  "Server mod": "Серверная часть",
  "Owns the entity, brain, tasks and memory. The integrated server counts.": "Владеет сущностью, мозгом, задачами и памятью. Встроенный сервер тоже считается.",
  "Engine": "Движок",
  "Pure Java: no Minecraft, no Fabric, no native audio.": "Чистая Java: без Minecraft, Fabric и нативного аудио.",
  "LLM / STT / TTS providers": "Провайдеры LLM / STT / TTS",
  "Optional cloud endpoints. Keys travel in headers only.": "Необязательные облачные эндпоинты. Ключи передаются только в заголовках.",
  "payloads": "пакеты",
  "embeds + ports": "встраивание + порты",
  "LLM HTTP": "LLM по HTTP",
  "STT / TTS": "STT / TTS",
  "Engine module": "Модуль движка",
  "Reusable pure Java library, embedded once in the mod jar.": "Переиспользуемая чисто-явовская библиотека, один раз встроенная в jar мода.",
  "Rows from generators, saved blueprints and structure templates, plus a bounded ghost placement with rotate, nudge, lift, expiry and a server-validated confirm that remembers the exact preview intent.": "Строки генераторов, сохранённых чертежей и шаблонов структур, а также ограниченная призрачная установка с поворотом, сдвигом, подъёмом, сроком действия и проверяемым сервером подтверждением, которое запоминает точное намерение предпросмотра.",
  "A confirmed build shows a board and a bounded 27-slot site chest; the owner pauses or resumes at the board, arms then confirms a cancel, and the chest takes only needed materials before staying as a normal leftover chest.": "Подтверждённая постройка показывает доску и ограниченный сундук площадки на 27 ячеек; владелец ставит паузу или продолжает у доски, сначала взводит, а затем подтверждает отмену, а сундук принимает только нужные материалы и после завершения остаётся обычным сундуком с остатками.",
  "foundation": "foundation",
  "Text, limits, diagnostics, persistence contracts.": "Текст, лимиты, диагностика, контракты хранения.",
  "execution": "execution",
  "Queue, tool and history contracts.": "Контракты очереди, инструментов и истории.",
  "agent": "agent",
  "Turn loop, planner, prompt, LLM protocols.": "Цикл хода, планировщик, промпт, протоколы LLM.",
  "features": "features",
  "Pure policies per skill.": "Чистые политики для каждого навыка.",
  "infrastructure": "infrastructure",
  "Config, speech HTTP, persistence.": "Конфиг, HTTP речи, хранение.",
  "Server side": "Серверная сторона",
  "Server": "Сервер",
  "The only place that touches the world, and only on the server thread.": "Единственное место, которое трогает мир, и только в серверном потоке.",
  "One lifecycle per server.": "Один жизненный цикл на сервер.",
  "Sessions, gateways, planner adapter.": "Сессии, шлюзы, адаптер планировщика.",
  "Active task, queue driver, persistence.": "Активная задача, драйвер очереди, сохранение.",
  "Minecraft kernel: movement, blocks, food, targeting, placement.": "Ядро Minecraft: движение, блоки, еда, наведение, размещение.",
  "Tasks and tools per skill.": "Задачи и инструменты каждого навыка.",
  "CompanionEntity and manager.": "CompanionEntity и менеджер.",
  "Protocol and commands.": "Протокол и команды.",
  "Nine, so hostiles target it.": "Девять — чтобы враждебные мобы целились в него.",
  "Client side": "Клиентская сторона",
  "Reads only data the server syncs.": "Читает только данные, синхронизированные сервером.",
  "Humanoid model, skin, armour, thought and speaking marks.": "Гуманоидная модель, скин, броня, метки мыслей и речи.",
  "Control screen and tabs.": "Экран управления и вкладки.",
  "Mic, push-to-talk, STT runtime.": "Микрофон, push-to-talk, рантайм STT.",
  "Speech playback, spatial mix, optional voice-chat output.": "Воспроизведение речи, пространственный микс, необязательный вывод через голосовой чат.",
  "Local models and native binding.": "Локальные модели и нативная привязка.",
  "YACL screen, optional.": "Экран YACL, необязательно.",
  "Rules that keep it working": "Правила, на которых всё держится",
  "Checked by tests and reviews": "Проверяются тестами и ревью",
  "Rules": "Правила",
  "Violating any of these breaks the mod in subtle ways.": "Нарушение любого из них тонко ломает мод.",
  "Server thread only": "Только серверный поток",
  "World access never leaves it.": "Доступ к миру никогда не покидает его.",
  "Late replies dropped": "Запоздалые ответы отбрасываются",
  "Generation counter after stop or logout.": "Счётчик поколений после остановки или выхода.",
  "Bad tool args": "Плохие аргументы инструмента",
  "Become an error result, never an exception.": "Становятся результатом-ошибкой, а не исключением.",
  "Ordered tool calls": "Упорядоченные вызовы",
  "Nameless calls": "Вызовы без имени",
  "Correlated calls": "Связанные вызовы",
  "A duplicated tool-call id from a provider is made unique so each call runs once, and a call with no id is refused before it can act.": "Повторяющийся идентификатор вызова инструмента от провайдера делается уникальным, поэтому каждый вызов выполняется один раз, а вызов без идентификатора отклоняется до каких-либо действий.",
  "Malformed arguments": "Некорректные аргументы",
  "Arguments sent as text instead of an object are refused before any default applies, so a garbled call cannot cancel work by accident.": "Аргументы, присланные текстом вместо объекта, отклоняются до подстановки значений по умолчанию, поэтому искажённый вызов не может случайно отменить работу.",
  "A provider tool call with no name is refused with an explanation and never freezes the turn, so the rest of the reply and the next message still work.": "Вызов инструмента без имени отклоняется с пояснением и никогда не подвешивает ход, поэтому остальная часть ответа и следующее сообщение продолжают работать.",
  "Anthropic and Gemini get one merged result message.": "Anthropic и Gemini получают одно объединённое сообщение с результатами.",
  "Only offered tools": "Только предложенные инструменты",
  "A call to a schema this request did not carry is refused without effect; request_tools unlocks a hidden group for the next request.": "Вызов схемы, которой не было в этом запросе, отклоняется без последствий; request_tools открывает скрытую группу для следующего запроса.",
  "Repeated failures": "Повторные неудачи",
  "An identical failing call runs once more, then reuses its recorded error.": "Идентичный неудачный вызов выполняется ещё раз, затем переиспользует записанную ошибку.",
  "Keys never leak": "Ключи не утекают",
  "Not in logs, URLs, toasts or toString.": "Ни в логах, ни в URL, ни в уведомлениях, ни в toString.",
  "Layer boundary": "Граница слоёв",
  "Pure code never imports Minecraft.": "Чистый код никогда не импортирует Minecraft.",
  "Cheap per tick": "Дёшево на тик",
  "Bounded work, resumable state.": "Ограниченная работа, возобновляемое состояние.",
  "Quiet screen": "Тихий экран",
  "Status lines, counters and failure reasons stay in the companion menu and logs, never in chat, the HUD or voice chat.": "Строки статуса, счётчики и причины отказов остаются в меню компаньона и логах, а не в чате, на экране или в голосовом чате.",

  /* ---- Memory & data ---- */
  "Per-owner files": "Файлы владельца",
  "<world>/friendai/ - one file per owner UUID, atomic writes, .bak recovery": "<world>/friendai/ — по файлу на UUID владельца, атомарная запись, восстановление из .bak",
  "Owner data": "Данные владельца",
  "Memory, profile, goals and free-time stores share one bounded runtime writer; it flushes latest-revision snapshots on a 5 s server-tick cadence, one store per tick and at most 64 records per flush. Unsupported versions are never overwritten.":
    "Память, профиль, цели и свободное время пишет один ограниченный по работе компонент: он сбрасывает снимки последней ревизии раз в 5 секунд по тикам сервера, по одному хранилищу за тик и не более 64 записей за сброс. Неподдерживаемые версии никогда не перезаписываются.",
  "Facts about players, trust, learned language, food rules.": "Факты об игроках, доверие, выученный язык, правила питания.",
  "Companion profile": "Профиль компаньона",
  "Name, language and address per owner, plus a description per companion (up to 2048 characters) that falls back to the owner's legacy description until the companion saves its own.": "Имя, язык и обращение владельца, а также описание для каждого компаньона (до 2048 символов), которое до первой собственной записи использует старое описание владельца.",
  "Goals": "Цели",
  "One primary and three background goals, lessons, replan budget.": "Одна главная и три фоновые цели, уроки, бюджет перепланирования.",
  "Free time": "Свободное время",
  "Shifts, history, cooldowns, away summaries, and shift.start/end/report records in the durable log.": "Смены, история, перезарядки, сводки об отсутствии и записи shift.start/end/report в постоянном логе.",
  "Instruction skills": "Инструктивные навыки",
  "19 builtins, global and owner records; list_skills and skill_help read, manage_skill writes.":
    "19 встроенных, общие и владельческие записи; list_skills и skill_help читают, manage_skill записывает.",
  "Named places with aliases, dimension and visits.": "Именованные места с псевдонимами, измерением и посещениями.",
  "Placed blocks": "Поставленные блоки",
  "Ledger of blocks it placed (cap 512).": "Журнал поставленных им блоков (лимит 512).",
  "Knowledge": "Знания",
  "Observed resources.": "Замеченные ресурсы.",
  "Trades": "Сделки",
  "Known villager trades.": "Известные сделки жителей.",
  "Blueprints": "Чертежи",
  "Saved layouts as JSON.": "Сохранённые схемы в JSON.",
  "In the world save": "В сохранении мира",
  "Companion entity + SavedData": "Сущность компаньона + SavedData",
  "Companion entity": "Сущность компаньона",
  "Saved with the world; versioned by Mojang's entity data.": "Сохраняется вместе с миром; версионируется данными сущностей Mojang.",
  "Inventory 27 slots": "Инвентарь, 27 слотов",
  "Plus six gear slots.": "Плюс шесть слотов снаряжения.",
  "Hunger and XP": "Голод и опыт",
  "Food, saturation, exhaustion, level.": "Еда, насыщение, истощение, уровень.",
  "Combat and pace": "Бой и темп",
  "Mode, style, pace.": "Режим, стиль, темп.",
  "Saved task queue": "Сохранённая очередь задач",
  "Bounded checkpoints, restored by stable keys; also keeps your own pause and your stop across a reload. Every job that was running — including two set aside because you paused them — comes back with its own checkpoint and the time it had left. A gather-and-craft order resumes as the same order, from what the companion now carries, and a search it was on is stopped instead of restarted with a fresh budget. A restored task keeps the time it had left, not a new full timeout. An open-ended job such as tending a farm keeps saving for as long as it runs, however many hours of active time it has accumulated. A world written by a newer version keeps its saved queue when an older version loads and saves it.": "Ограниченные чекпоинты, восстанавливаются по стабильным ключам; ещё и сохраняет вашу паузу и вашу остановку между перезапусками. Каждая задача, которая выполнялась, — в том числе две отложенные из-за вашей паузы, — возвращается со своим чекпоинтом и оставшимся у неё временем. Заказ на добычу и крафт продолжается тем же заказом, из того, что спутник несёт сейчас, а прерванный поиск останавливается, а не начинается заново с новым бюджетом. Восстановленная задача получает только оставшееся у неё время, а не новый полный тайм-аут. Бессрочная задача вроде ухода за фермой продолжает сохраняться, сколько бы часов активного времени она ни накопила. Мир, записанный более новой версией, сохраняет свою очередь и в более старой версии.",
  "Companion roster": "Список компаньонов",
  "Every registered companion of an owner: identity, name, state, creation order and last body. The oldest published one is the primary the older commands and packets mean; a reserved or published slot counts against the per-owner limit, and a newer format or an unreadable row is kept read-only instead of overwritten.": "Каждый зарегистрированный компаньон владельца: идентичность, имя, состояние, порядок создания и последнее тело. Старейший опубликованный — основной, его имеют в виду старые команды и пакеты; зарезервированный или опубликованный слот считается в лимите владельца, а более новый формат или нечитаемая строка сохраняются только для чтения, а не перезаписываются.",
  "Companion strip": "Полоса компаньонов",
  "Each companion has a tab above the page navigation. The menu remembers the last page you visited for each companion while it is open. Overview, feelings and task history follow the selected companion. The owner's catalogues, including memory, skills and places, are shared. Use + to create a companion or the overflow button to reach more tabs.": "У каждого компаньона своя вкладка над списком страниц. Пока меню открыто, оно запоминает последнюю страницу для каждого компаньона. Обзор, чувства и история задач относятся к выбранному компаньону. Память, навыки и места общие для всех компаньонов владельца. Нажмите «+», чтобы создать компаньона, или откройте следующий ряд вкладок.",
  "Carry data": "Данные переноски",
  "Body captured at death + last five deaths, per companion; the old per-owner row still mirrors the primary.": "Тело, снятое при смерти, и последние пять смертей, для каждого компаньона; старая строка владельца по-прежнему зеркалит основного.",
  "Anchors": "Якоря",
  "One row per companion and one legacy owner row for the primary, used to load a companion on startup; restored eight at a time per tick.": "Строка на каждого компаньона и одна старая строка владельца для основного, для загрузки компаньона при старте; восстановление по восемь за тик.",
  "Settings & caches": "Настройки и кэши",
  "config/ and the game directory": "config/ и каталог игры",
  "Settings": "Настройки",
  "API keys may be written as env:NAME so they never sit in a file.": "Ключи API можно писать как env:NAME, чтобы они не лежали в файле.",
  "Server config v32": "Серверный конфиг v32",
  "Automatic config upgrades": "Автоматическое обновление конфигурации",
  "Validated upgrades with unique backups; unknown and future formats stay read-only.": "Проверка перед обновлением и отдельные резервные копии; неизвестные и будущие форматы остаются только для чтения.",
  "Tasks, agent, places, free time, chunk loading, build pace, and the per-owner companion limit (10 by default, 0 for no cap).": "Задачи, агент, места, свободное время, загрузка чанков, темп строительства и лимит компаньонов на владельца (по умолчанию 10, 0 — без лимита).",
  "Client config v11": "Клиентский конфиг v11",
  "Voice recognition and synthesis, UI.": "Распознавание и синтез речи, интерфейс.",
  "Speech models": "Модели речи",
  "Whisper plus Parakeet, Nemotron and GigaAM; pinned hashes.": "Whisper, Parakeet, Nemotron и GigaAM; закреплённые хэши.",
  "Piper voices": "Голоса Piper",
  "Five catalogued voices.": "Пять голосов из каталога.",
  "Skins": "Скины",
  "Fetched and cached by hash.": "Скачиваются и кэшируются по хэшу.",
  "Atomic save": "Атомарное сохранение",
  "Temp file then move.": "Временный файл, затем перемещение.",
  "The memory book": "Книга памяти",
  "What it remembers and who may see it": "Что он помнит и кто это может видеть",
  "Rights are checked per subject on every read, write and forget.": "Права проверяются по субъекту при каждом чтении, записи и удалении.",
  "Facts": "Факты",
  "Per subject, five categories.": "По субъектам, пять категорий.",
  "Player records": "Записи об игроках",
  "Trust level per player.": "Уровень доверия для каждого игрока.",
  "Learned language": "Выученный язык",
  "First confident sample, switches after three; once you forget it, the next message counts as a fresh first sample.": "Первый уверенный образец; смена после трёх подряд; после забывания языка следующее сообщение считается новым первым образцом.",
  "Food rules": "Правила питания",
  "Allow and forbid lists.": "Списки разрешённого и запрещённого.",
  "Guest privacy": "Приватность гостей",
  "A guest sees only facts about themself.": "Гость видит только факты о себе.",
  "Trust confirmation": "Подтверждение доверия",
  "Owner confirms changes.": "Владелец подтверждает изменения.",
  "Goals & free time": "Цели и свободное время",
  "What it does when nobody gives orders": "Что он делает, когда никто не даёт приказов",
  "Free time": "Свободное время",
  "The companion's own owner work, the active owner goal plan it carries and the quiet spell after you last spoke to it always come first.": "Задачи владельца у этого компаньона, активный план его цели и тихий период после вашей последней реплики ему всегда в приоритете.",
  "Primary goal": "Главная цель",
  "With criteria and a replan budget.": "С критериями и бюджетом перепланирования.",
  "Background goals": "Фоновые цели",
  "Goal evidence kept": "Доказательство цели сохраняется",
  "A finished goal a waiting plan still names stays answered until that plan no longer needs it, so a held step never stalls on a forgotten goal.": "Завершённая цель, на которую всё ещё ссылается ожидающий план, остаётся доступной, пока этот план её не отпустит, поэтому удерживаемый шаг не застревает из-за забытой цели.",
  "Up to three more.": "Ещё до трёх.",
  "Lessons": "Уроки",
  "Up to five short notes.": "До пяти коротких заметок.",
  "Continuous actions": "Непрерывные действия",
  "While a goal plan runs its last steps, a free-time shift nears its end or an idle spell is about to expire, the next plan or deterministic reflex is prepared in the background and admitted on the boundary tick; a changed order, goal, authority, pause, stop or queue change drops it silently, and a reload forgets it.": "Пока план цели выполняет последние шаги, смена свободного времени подходит к концу или скоро истекает время простоя, следующий план или детерминированный рефлекс готовится в фоне и подключается на границе в том же тике; изменённый приказ, цель, права, пауза, остановка или содержимое очереди молча отбрасывают его, а перезагрузка его забывает.",
  "Reflex shifts": "Рефлекторные смены",
  "Hunger, sleep, shelter, unload, farm.": "Голод, сон, укрытие, разгрузка, ферма.",
  "Spending floors|Owner-set minimum carried stock per item that autonomous crafting, smelting and storage withdrawals must leave untouched; owner orders, handovers and emergency self-care are unaffected.": "Неприкосновенный запас|Заданный владельцем минимум предметов, который автономные ремесло, плавка и изъятие из хранилищ не должны расходовать; приказы владельца, передачи и срочная забота не ограничены.",
  "Work bounds|Optional named places approved for autonomous construction, wood gathering and mining, plus a free-time travel limit from the remembered base; owner orders ignore them and empty lists or zero keep the old unrestricted behavior.": "Границы работы|Необязательные именованные места, разрешённые для автономного строительства, лесозаготовки и добычи, плюс лимит перемещения в свободное время от запомненной базы; приказы владельца их игнорируют, а пустые списки или ноль сохраняют прежнее поведение без ограничений.",
  "Free-time priority|Owner-set lasting preference (food and farming, or base and workshop) that ranks eligible non-urgent needs and development milestones while urgent care, orders, wishes and permissions stay first; shown in the free-time status with the reason for temporary other work.": "Приоритет свободного времени|Длительное предпочтение владельца (еда и фермерство либо база и мастерская), которое ранжирует допустимые несрочные нужды и цели развития, сохраняя впереди срочную заботу, приказы, пожелания и разрешения; показывается в статусе свободного времени вместе с причиной временной другой работы.",
  "Crew development|While the leader works on a free-time development milestone, every idle same-dimension sibling immediately gets its own unclaimed milestone shift and planner request; paused, stopped, busy or cooling teammates stay untouched.": "Развитие экипажа|Пока лидер работает над целью развития в свободное время, каждый свободный напарник в том же измерении сразу получает собственную незанятую цель и запрос планировщику; приостановленные, остановленные, занятые или остывающие напарники остаются нетронутыми.",
  "Development plan|Keeps one milestone from shelter, beds, food, lighting, storage, workshop or gear across short shifts and reloads, with a measurable completion condition, material target, next step and blocker from real world facts; siblings skip shared facilities already claimed.": "План развития|Сохраняет одну цель — укрытие, кровати, еду, свет, хранение, мастерскую или снаряжение — между короткими сменами и перезагрузками, с измеримым условием выполнения, целью по материалам, следующим шагом и блокировкой по реальным фактам мира; братья пропускают уже занятые общие объекты.",
  "Wish shifts": "Смены по просьбе",
  "A shift you asked for does what your words name, or says in one line that it could not plan it; it never takes up unrelated work because another need was pressing.": "Смена, которую вы попросили, делает то, что названо в ваших словах, либо одной строкой говорит, что не смогла это спланировать; она никогда не берётся за постороннюю работу из-за того, что другая нужда была важнее.",
  "Building switch": "Переключатель строительства",
  "LLM chooses, budgeted per hour for each companion; an answer that arrives after free time was switched off, or after you left with offline work disabled, starts nothing.": "Выбирает LLM, бюджет по часам у каждого компаньона; ответ, пришедший после выключения свободного времени или после вашего выхода с запрещённой работой без вас, ничего не запускает.",
  "Fallback ladder": "Запасная лестница",
  "Wood, stone, iron, diamond.": "Дерево, камень, железо, алмаз.",
  "Draft released": "Черновик отменён",
  "A shift that ends while its plan is still being drafted — time ran out, you came back, you paused it — drops that draft, so the next shift is not held up by a reply that can no longer be used.": "Смена, закончившаяся, пока её план ещё составлялся — вышло время, вы вернулись, вы поставили компаньона на паузу, — отменяет этот черновик, чтобы следующей смене не пришлось ждать ответа, который уже нельзя применить.",
  "Idle watchdog": "Сторожевой таймер простоя",
  "Expires unanswered choices. A quiet agenda can rest.": "Закрывает запросы, оставшиеся без ответа. Если подходящих дел нет, компаньон отдыхает.",
  "Away summary": "Сводка об отсутствии",
  "Routines": "Расписания",
  "One owner-set timetable with a phase or interval, saved across restarts and reattached to a queued plan after a crash.": "Одно расписание владельца с фазой дня или интервалом, сохраняется между перезапусками и после сбоя снова привязывается к уже поставленному плану.",
  "Tells you what happened.": "Рассказывает, что произошло."
};

/* ---- reference pages: testing, logging, debugging, protocol, persistence, CI ---- */
Object.assign(RU, {
  /* ---- chrome ---- */
  "The map": "Карта",
  "Internals": "Внутренности",
  "Filter sections": "Фильтр разделов",
  "Previous section": "Предыдущий раздел",
  "Next section": "Следующий раздел",
  "Sections": "Разделы",
  "GameTest classes": "классов GameTest",
  "CI shards": "шардов CI",
  "COMPANION MAP": "КАРТА КОМПАНЬОНА",
  "BUILT FROM THE TOOL CATALOG AND ARCHITECTURE.MD": "СОБРАНО ИЗ КАТАЛОГА ИНСТРУМЕНТОВ И ARCHITECTURE.MD",
  "Testing": "Тестирование",
  "Logging": "Логирование",
  "Debug & Diagnostics": "Отладка и диагностика",
  "Network Protocol": "Сетевой протокол",
  "Config & Persistence": "Настройки и сохранения",
  "Build, CI & Release": "Сборка, CI и релиз",

  /* ---- testing ---- */
  "Two suites, one gate": "Два набора тестов, один шлюз",
  "Pure logic is proven by unit tests, world behaviour by in-game GameTests, and both run in CI as one required check. While working, run only the group that covers your change; the full suite belongs to CI.":
    "Чистая логика доказывается юнит-тестами, поведение в мире — GameTest'ами, и оба набора входят в один обязательный шлюз CI. Во время работы запускайте только группу, покрывающую изменение; полный прогон — дело CI.",
  "Engine unit tests": "Юнит-тесты движка",
  "`engine/src/test`: queue, planner, policies, LLM protocols, config migration. No Minecraft, no Fabric.":
    "`engine/src/test`: очередь, планировщик, политики, протоколы LLM, миграции конфигурации. Без Minecraft и Fabric.",
  "Root unit tests": "Юнит-тесты мода",
  "`src/test`: server adapters, tools and features, run without booting a game.":
    "`src/test`: серверные адаптеры, инструменты и фичи, без запуска игры.",
  "135 classes in the separate `friendai-gametest` mod, in one shared world, six CI shards.":
    "135 классов в отдельном моде `friendai-gametest`, в общем мире, шесть шардов CI.",
  "Client UI test": "Тест клиентского интерфейса",
  "`runClientGameTest` checks eight locales, integrated and dedicated connections, skins and voice reconnect. A second mode disables YACL and Mod Menu.":
    "`runClientGameTest` проверяет восемь локалей, встроенный и выделенный серверы, скины и голос после переподключения. Второй режим отключает YACL и Mod Menu.",
  "The required check: unit suites, server and client GameTests, formatting, packaging, shard map and docs links.":
    "Обязательная проверка: юнит-наборы, серверные и клиентские GameTest, форматирование, сборка, карта шардов и ссылки в документации.",
  "display": "экран",
  "required": "обязательно",
  "Unit suites": "Юнит-наборы",
  "JUnit 5, hand-written fakes, no mocking framework": "JUnit 5, рукописные фейки, без библиотек моков",
  "Fast tests that pin behaviour, boundaries, state transitions and failure paths.":
    "Быстрые тесты, закрепляющие поведение, границы, переходы состояний и пути отказа.",
  "Engine suite": "Набор движка",
  "`engine/src/test` proves pure logic: plan queue, pathfinding, combat policy, protocols, migrations.":
    "`engine/src/test` доказывает чистую логику: очередь планов, поиск пути, боевая политика, протоколы, миграции.",
  "Root suite": "Набор мода",
  "`src/test` proves Minecraft-side adapters and features without starting a game.":
    "`src/test` доказывает адаптеры и фичи на стороне Minecraft без запуска игры.",
  "Test fixtures": "Тестовые фикстуры",
  "`engine/src/testFixtures` holds reusable fakes; they never enter the shipped jar.":
    "`engine/src/testFixtures` хранит переиспользуемые фейки; они не попадают в собранный jar.",
  "Reusable fakes": "Переиспользуемые фейки",
  "Package rules": "Правила пакетов",
  "`PackageDependencyRules` fails the build when the engine imports Minecraft.":
    "`PackageDependencyRules` валит сборку, если движок импортирует Minecraft.",
  "Scenario baselines": "Сценарные эталоны",
  "`ScenarioBaselineTest` replays JSON scenarios through the real turn loop with fakes.":
    "`ScenarioBaselineTest` прогоняет JSON-сценарии через настоящий цикл хода с фейками.",
  "A separate mod, one shared world, six CI shards": "Отдельный мод, один общий мир, шесть шардов CI",
  "In-game tests that drive the real server thread, entity, tasks and world.":
    "Тесты в игре, которые работают с настоящим серверным потоком, сущностью, задачами и миром.",
  "Separate mod": "Отдельный мод",
  "`friendai-gametest` registers 135 classes in `src/gametest/resources/fabric.mod.json`.":
    "`friendai-gametest` регистрирует 135 классов в `src/gametest/resources/fabric.mod.json`.",
  "Shards": "Шарды",
  "`.github/gametest-shards.json` splits them into six CI shards, one class per server boot.":
    "`.github/gametest-shards.json` делит их на шесть шардов CI, по одному классу на запуск сервера.",
  "Shard check": "Проверка шардов",
  "`verifyGametestShards` fails a class that is missing, listed twice or unknown.":
    "`verifyGametestShards` валит класс, которого нет в карте, который указан дважды или неизвестен.",
  "Shared world": "Общий мир",
  "Each test owns its block type and arena; counts are filtered by type.":
    "Каждый тест берёт свой тип блока и свою арену; подсчёты фильтруются по типу.",
  "`platform`, `platformAt`, `enclose` and `mockPlayerAt` build safe arenas and players.":
    "`platform`, `platformAt`, `enclose` и `mockPlayerAt` строят безопасные арены и игроков.",
  "Records one line per tick; a hang prints its last ticks and CI uploads the log.":
    "Пишет строку на тик; зависание печатает последние тики, а CI загружает лог.",
  "Filtered runs": "Запуск с фильтром",
  "One glob: `-Dfabric-api.gametest.filter=friendai-gametest:<class>_tests_*`.":
    "Один глоб: `-Dfabric-api.gametest.filter=friendai-gametest:<class>_tests_*`.",
  "What each kind proves": "Что доказывает каждый вид",
  "Golden files, language files, the tool catalog": "Эталоны, языковые файлы, каталог инструментов",
  "Proof": "Доказательство",
  "Each check guards a different failure, and each one can fail.":
    "Каждая проверка сторожит свой отказ, и каждая умеет падать.",
  "Prompt goldens": "Эталоны промпта",
  "`PromptGoldenTest` pins the system prompt; `updatePromptGolden` rewrites it on purpose.":
    "`PromptGoldenTest` закрепляет системный промпт; `updatePromptGolden` переписывает его осознанно.",
  "Language files": "Языковые файлы",
  "`LangFilesTest` compares every locale, every key and every placeholder, and flags unknown keys.":
    "`LangFilesTest` сравнивает все локали, все ключи и все подстановки и ловит неизвестные ключи.",
  "Tool catalog": "Каталог инструментов",
  "A GameTest fails until every registered tool has a catalog entry.":
    "GameTest падает, пока у каждого зарегистрированного инструмента нет записи в каталоге.",
  "Client UI": "Клиентский интерфейс",
  "`runClientGameTest` checks fields, transitions, save/cancel/reset and all eight shipped languages.":
    "`runClientGameTest` проверяет поля, переходы, сохранение, отмену, сброс и все восемь поставляемых языков.",
  "Break it once": "Сломай один раз",
  "A test written beside its code is proven by breaking the guarded line and watching the red.":
    "Тест, написанный рядом с кодом, доказывается поломкой охраняемой строки и красным прогоном.",
  "A green first run": "Зелёный первый прогон",
  "Proves nothing on its own: that is why the break-it step is part of the batch.":
    "Сам по себе ничего не доказывает: поэтому шаг «сломай» входит в ту же пачку.",
  "The gates": "Шлюзы",
  "What CI requires before anything merges": "Что требует CI до слияния",
  "Gates": "Шлюзы",
  "Nothing merges on a red or pending gate.": "Ничего не сливается на красном или незавершённом шлюзе.",
  "Unit suites, server and client GameTests, `spotlessCheck`, packaging, the shard map and docs links.":
    "Юнит-наборы, серверные и клиентские GameTest, `spotlessCheck`, сборка, карта шардов и ссылки в документации.",
  "Commit lint gate": "Шлюз коммитов",
  "Conventional commits and a conventional PR title.": "Conventional commits и conventional заголовок PR.",
  "Docs links": "Проверка ссылок",
  "`scripts/check-docs.sh` checks relative links, anchors and table cell counts.":
    "`scripts/check-docs.sh` проверяет относительные ссылки, якоря и число ячеек в таблицах.",
  "Workflow lint": "Линт воркфлоу",
  "`actionlint` and `shellcheck` over the workflows and scripts.":
    "`actionlint` и `shellcheck` по воркфлоу и скриптам.",
  "`actionlint` and `shellcheck` over workflows and scripts.":
    "`actionlint` и `shellcheck` по воркфлоу и скриптам.",
  "Nightly": "Ночной прогон",
  "The whole suite in one server, the only cross-class run.":
    "Весь набор в одном сервере — единственный прогон, где классы встречаются.",
  "A tag must match `mod_version`, sit on `origin/main` and have a green CI run.":
    "Тег должен совпадать с `mod_version`, стоять на `origin/main` и иметь зелёный прогон CI."
});

/* ---- logging ---- */
Object.assign(RU, {
  "One record per thing that happened": "Одна запись на каждое событие",
  "Every brain turn, tool call, task and shift writes a durable JSONL record under `logs/friendai/`. The same record carries a `cause` link, so an error can be walked back to the turn that started it.":
    "Каждый ход, вызов инструмента, задача и смена пишут долговечную запись JSONL в `logs/friendai/`. У записи есть ссылка `cause`, поэтому ошибку можно проследить назад до хода, который её начал.",
  "Every brain turn, tool call, task and shift writes a durable JSONL record under the current world's `friendai/logs/`. The same record carries a `cause` link, so an error can be walked back to the turn that started it.":
    "Каждый ход, вызов инструмента, задача и смена пишут долговечную запись JSONL в `friendai/logs/` текущего мира. У записи есть ссылка `cause`, поэтому ошибку можно проследить назад до хода, который её начал.",
  "Brain, tool, task, shift": "Мозг, инструмент, задача, смена",
  "Callers emit typed records: identity keys, level, category, event, bounded data.":
    "Источники пишут типизированные записи: ключи идентичности, уровень, категорию, событие, ограниченные данные.",
  "Redacts secrets first, then truncates, then fans out to every sink.":
    "Сначала вычищает секреты, потом обрезает, потом раздаёт во все приёмники.",
  "DebugLog ring": "Кольцо DebugLog",
  "Bounded live buffer behind the Log tab and `read_log`.":
    "Ограниченный живой буфер для вкладки Log и `read_log`.",
  "JSONL files": "Файлы JSONL",
  "Server, per-owner and client trees with rotation, retention and a generated digest.":
    "Деревья сервера, владельцев и клиента с ротацией, хранением и сгенерированным дайджестом.",
  "Digest .md": "Дайджест .md",
  "A closed file's chain rendered as prose; safe to delete, regenerated on demand.":
    "Цепочка закрытого файла, изложенная прозой; можно удалять, создаётся заново.",
  "Search and diagnose": "Поиск и диагностика",
  "`logs_search`, `/friendai diagnose`, the Log tab and the digest read the same records.":
    "`logs_search`, `/friendai diagnose`, вкладка Log и дайджест читают одни и те же записи.",
  "live": "живой",
  "prose": "прозой",
  "`<world>/friendai/logs/` plus `<gameDir>/logs/friendai/`": "`<world>/friendai/logs/` и `<gameDir>/logs/friendai/`",
  "Each world owns its server tree and the shared root keeps the client records and the world index; `/friendai logs path` and the Open log folder button point at the current world.":
    "У каждого мира своё серверное дерево, а общий корень хранит клиентские записи и индекс миров; `/friendai logs path` и кнопка открытия папки указывают на текущий мир.",
  "Lifecycle records and every warn or error from `friendai*` loggers, inside the world.":
    "Записи жизненного цикла и все warn/error логгеров `friendai*`, внутри мира.",
  "One owner's brain, tool, task and queue records, inside the world.":
    "Записи мозга, инструментов, задач и очереди одного владельца, внутри мира.",
  "One line per world load and close: time, world, path, boot and versions.":
    "Одна строка на загрузку и закрытие мира: время, мир, путь, boot и версии.",
  "The `/friendai diagnose` bundle, inside the world.": "Пакет `/friendai diagnose`, внутри мира.",
  "One world, one tree": "Один мир — одно дерево",
  "A companion can only search the world it lives in; a busy world cannot prune another's history.":
    "Компаньон ищет только в мире, где живёт; активный мир не вытесняет историю другого.",
  "Before 0.203.0": "До 0.203.0",
  "`server/` and `owners/` left at the shared root stay untouched and unread.":
    "`server/` и `owners/` в общем корне остаются нетронутыми и не читаются.",
  "50 MiB per world, 7 days, 20 sessions per owner by default.":
    "50 МиБ на мир, 7 дней, 20 сессий на владельца по умолчанию.",
  "Where the files are": "Где лежат файлы",
  "Log tree": "Дерево логов",
  "`/friendai logs path` and the Open log folder button are authoritative; the folder can be anywhere.":
    "`/friendai logs path` и кнопка открытия папки — истина в последней инстанции; папка может быть где угодно.",
  "Lifecycle records and every warn or error from `friendai*` loggers.":
    "Записи жизненного цикла и все warn/error логгеров `friendai*`.",
  "One owner's brain, tool, task and queue records.":
    "Записи мозга, инструментов, задач и очереди одного владельца.",
  "Client and speech records, written on the client only.":
    "Клиентские записи и записи речи — только на клиенте.",
  "The `/friendai diagnose` bundle.": "Пакет `/friendai diagnose`.",
  "A generated one-page schema, event table and jq recipes.":
    "Сгенерированная одностраничная схема, таблица событий и рецепты jq.",
  "Singleplayer": "Одиночная игра",
  "The client folder equals the server folder only in singleplayer.":
    "Папка клиента совпадает с папкой сервера только в одиночной игре.",
  "What a record holds": "Что содержит запись",
  "Fields worth knowing when you are reading": "Поля, которые стоит знать при чтении",
  "Record": "Запись",
  "One JSON object per line, with a header on line one.":
    "Один JSON-объект на строку, заголовок в первой строке.",
  "seq and cause": "seq и cause",
  "`cause` is the seq of the record that caused this one, so a chain is walkable backwards.":
    "`cause` — это seq записи, вызвавшей эту, так что цепочку можно идти назад.",
  "Identity keys": "Ключи идентичности",
  "category and event": "категория и событие",
  "`brain`, `tool`, `task`, `queue`, `speech`, `log` and their event names.":
    "`brain`, `tool`, `task`, `queue`, `speech`, `log` и имена их событий.",
  "level": "уровень",
  "durationMs and data": "durationMs и данные",
  "Bounded values, redacted before they are truncated.":
    "Ограниченные значения, вычищенные до обрезки.",
  "Spans and timings": "Спаны и тайминги",
  "`TaskLogSpan`, `ExecutionTiming`, holds versus gaps (`clock.gap` says `slow-tick` for work it measured, `paused` for the pause menu, otherwise `unknown`), bounded stall snapshots.":
    "Промежутки и тайминги: `TaskLogSpan`, `ExecutionTiming`, удержания против пауз (`clock.gap` говорит `slow-tick` о своей измеренной работе, `paused` — о меню паузы, иначе `unknown`), ограниченные снимки застоя.",
  "Levels, retention and privacy": "Уровни, хранение и приватность",
  "What is written, how much, and what never is": "Что пишется, сколько и что — никогда",
  "Policy": "Политика",
  "Configured keys become `***` before any sink, on the pipeline and on the log4j bridge.":
    "Настроенные ключи становятся `***` до любого приёмника — и в конвейере, и в мосте log4j.",
  "`normal` records metadata only; `detailed` adds prompt and reply bodies after redaction.":
    "`normal` пишет только метаданные; `detailed` добавляет тексты промпта и ответа после вычистки.",
  "Rotation": "Ротация",
  "8 MiB per file, then `-2` and `-3` parts.": "8 МиБ на файл, затем части `-2` и `-3`.",
  "Retention": "Хранение",
  "50 MiB total, 7 days, 20 sessions per owner by default.":
    "50 МиБ всего, 7 дней, 20 сессий на владельца по умолчанию.",
  "Never block": "Никогда не блокирует",
  "The writer drops records instead of stalling the server and writes one `log.dropped` line.":
    "Писатель теряет записи вместо остановки сервера и пишет одну строку `log.dropped`.",
  "Torn last line": "Оборванная последняя строка",
  "A crash-truncated line is skipped by readers instead of breaking the file.":
    "Обрезанная падением строка пропускается читателями, а не ломает файл.",
  "Detailed is a decision": "Detailed — это решение",
  "Do not raise it on a server carrying other people's chat without their knowledge.":
    "Не поднимайте его на сервере с чужим чатом без ведома этих людей.",
  "Reading it back": "Как это читать",
  "Four ways in, one source of truth": "Четыре входа, один источник истины",
  "Readers": "Читатели",
  "The ring, the files and the bundle all project the same records.":
    "Кольцо, файлы и пакет показывают одни и те же записи.",
  "Log tab": "Вкладка Log",
  "Operator-only live tail with trace and execution prefixes, then the task's own detail; Pause freezes it.":
    "Живой хвост только для оператора: префиксы trace и execution, затем собственное описание задачи; Pause замораживает.",
  "The companion reads its own recent ring, owner only.":
    "Компаньон читает своё недавнее кольцо, только владелец.",
  "Owner-only search by level, category, event, turn, task, trace, execution or request.":
    "Поиск только для владельца по уровню, категории, событию, ходу, задаче, trace, execution или запросу.",
  "Digest": "Дайджест",
  "A `.md` beside each closed file renders the same chain as prose.":
    "`.md` рядом с каждым закрытым файлом излагает ту же цепочку прозой.",
  "Commands": "Команды",
  "Never paste unread": "Не вставляйте непрочитанное",
  "A bundle can hold coordinates and, at `detailed`, prompt text.":
    "Пакет может содержать координаты и, при `detailed`, текст промпта."
});

/* ---- debugging and diagnostics ---- */
Object.assign(RU, {
  "Three answers to 'what just happened'": "Три ответа на вопрос «что только что было»",
  "The live ring answers now, the files answer after the fact, and a bundle answers a report. All three carry the same identity keys, so a menu row, a log line and an incident timeline line up.":
    "Живое кольцо отвечает сейчас, файлы — после факта, а пакет — на отчёт. У всех трёх одни и те же ключи идентичности, поэтому строка меню, строка лога и таймлайн инцидента совпадают.",
  "Something looks wrong": "Что-то не так",
  "The companion did not do what you asked, stopped, or repeated itself.":
    "Компаньон сделал не то, остановился или повторяется.",
  "Bounded live buffer, redacted then truncated; the Log tab tails it.":
    "Ограниченный живой буфер, вычищенный и обрезанный; вкладка Log следит за ним.",
  "The durable tree with `cause` links between records.":
    "Долговечное дерево со связями `cause` между записями.",
  "A tick-by-tick timeline written by a GameTest; a hang leaves it in the shard log.":
    "Таймлайн по тикам, который пишет GameTest; зависание оставляет его в логе шарда.",
  "Operator-only live view with pause.": "Живой вид только для оператора, с паузой.",
  "diagnose bundle": "Пакет diagnose",
  "Manifest, event excerpt and incident timeline, bounded and partial-aware.":
    "Манифест, выдержка событий и таймлайн инцидента — ограниченные и с пометкой о неполноте.",
  "CI artifact": "Артефакт CI",
  "A failing shard uploads `build/gametest-shards/<class>.log`.":
    "Упавший шард загружает `build/gametest-shards/<class>.log`.",
  "A report someone can act on": "Отчёт, по которому можно действовать",
  "Evidence first: the failing record, its chain, and what the task was doing.":
    "Сначала доказательства: упавшая запись, её цепочка и то, чем занималась задача.",
  "The live ring": "Живое кольцо",
  "What the operator sees while it happens": "Что видит оператор в момент события",
  "Live": "Живое",
  "A bounded buffer, not a file: it is fast, lossy and redacted.":
    "Ограниченный буфер, а не файл: быстрый, с потерями и вычищенный.",
  "Bounded ring, redacted then truncated, and it never reuses the file sequence.":
    "Ограниченное кольцо, вычищенное и обрезанное; последовательность файла не переиспользуется.",
  "Operator tail with trace and execution prefixes; Pause freezes it.":
    "Хвост для оператора с префиксами trace и execution; Pause его замораживает.",
  "Debug tab": "Вкладка Debug",
  "Incident bundle, session facts and the per-connection movement overlay switch.":
    "Пакет инцидента, факты сессии и переключатель оверлея движения для соединения.",
  "`onReply` reports the text a player actually heard, not the draft.":
    "`onReply` сообщает текст, который игрок действительно услышал, а не черновик.",
  "Writes every prompt line, tool call, result, provider error and token usage.":
    "Пишет каждую строку промпта, вызов инструмента, результат, ошибку провайдера и расход токенов.",
  "The incident bundle": "Пакет инцидента",
  "Bundle": "Пакет",
  "Written atomically into its own bounded directory with retention.":
    "Пишется атомарно в свой ограниченный каталог с хранением.",
  "Versions, masked config, session identity.": "Версии, маскированный конфиг, идентичность сессии.",
  "A record-boundary excerpt around the incident.": "Выдержка по границам записей вокруг инцидента.",
  "A bounded, partial-aware timeline of the same records.":
    "Ограниченный таймлайн тех же записей с пометкой о неполноте.",
  "The queue, task history and the first thing to read.":
    "Очередь, история задач и первое, что стоит прочитать.",
  "Two-second barrier": "Двухсекундный барьер",
  "Waits at most two seconds for the writer, then says what is missing instead of lying.":
    "Ждёт писатель не больше двух секунд, потом честно говорит, чего не хватает.",
  "Redacted": "Вычищено",
  "Config masks and credential-free URLs, on every file in the bundle.":
    "Маски конфига и URL без учётных данных — в каждом файле пакета.",
  "Finding the cause": "Найти причину",
  "From a symptom to the record that explains it": "От симптома к записи, которая его объясняет",
  "Method": "Метод",
  "Read the failing line, then walk `cause` backwards until it is zero.":
    "Прочитайте упавшую строку, затем идите по `cause` назад, пока не станет ноль.",
  "Find the error": "Найдите ошибку",
  "Follow the chain": "Идите по цепочке",
  "`jq -c 'select(.seq==N or .cause==N)'` until `cause` is 0.":
    "`jq -c 'select(.seq==N or .cause==N)'`, пока `cause` не станет 0.",
  "Correlate": "Сопоставьте",
  "`turn` groups one chat turn; `task`, `job` and `plan` group execution.":
    "`turn` группирует один ход; `task`, `job` и `plan` — исполнение.",
  "Widen only when needed": "Расширяйте только при необходимости",
  "Then `/friendai diagnose`, not before.": "Тогда `/friendai diagnose`, и не раньше.",
  "A hanging test": "Зависший тест",
  "`TaskTrace` prints the last twelve ticks every six hundred failed ticks, at most twice.":
    "`TaskTrace` печатает последние двенадцать тиков каждые шестьсот неудачных, максимум дважды.",
  "A stall": "Зависание",
  "`TaskDiagnosticEpisode` records what the task was doing when it stalled.":
    "`TaskDiagnosticEpisode` записывает, чем задача занималась в момент зависания.",
  "Privacy when sharing": "Приватность при передаче",
  "A bundle is evidence, not a transcript dump": "Пакет — это доказательство, а не дамп переписки",
  "Sharing": "Передача",
  "Operator-gated on the server; an owner sees only their own subtree.":
    "На сервере только для оператора; владелец видит лишь своё поддерево.",
  "Operator only": "Только оператор",
  "Brain log, prompt, perception text and debug tools are gated by `DebugAccess` on the server.":
    "Лог мозга, промпт, текст восприятия и отладочные инструменты закрыты `DebugAccess` на сервере.",
  "Owner scope": "Область владельца",
  "`/friendai logs path` prints an owner their own subtree, an operator the root.":
    "`/friendai logs path` показывает владельцу его поддерево, оператору — корень.",
  "Masks": "Маски",
  "Config values are masked; URLs carry no credentials.":
    "Значения конфига маскированы; в URL нет учётных данных.",
  "Not in logs, chat, exception messages or `toString()`.":
    "Ни в логах, ни в чате, ни в тексте исключений, ни в `toString()`.",
  "Read before pasting": "Прочитайте перед вставкой",
  "A `detailed` file can contain prompt and reply text.":
    "Файл `detailed` может содержать текст промпта и ответа."
});

/* ---- network protocol ---- */
Object.assign(RU, {
  "One versioned protocol": "Один версионированный протокол",
  "Client and server talk through one family and operation protocol over Fabric payloads. The codecs are pure, bounded and live in the engine; the Fabric wrappers only move bytes.":
    "Клиент и сервер говорят через один протокол семейств и операций поверх Fabric-пейлоадов. Кодеки чистые, ограниченные и живут в движке; обёртки Fabric только переносят байты.",
  "Client joins": "Клиент заходит",
  "The server creates a pending session for the player.":
    "Сервер создаёт ожидающую сессию для игрока.",
  "Bounded version and capability offer.": "Ограниченное предложение версии и возможностей.",
  "Requests stay closed until the server accepts it; a pending handshake expires after 100 ticks.":
    "Запросы закрыты, пока сервер не примет; ожидающее рукопожатие истекает через 100 тиков.",
  "Family and operation IDs, a monotonic request ID, a typed body, bounded.":
    "ID семейства и операции, монотонный ID запроса, типизированное тело, всё ограничено.",
  "Server dispatch": "Диспетчеризация на сервере",
  "Validates the connection, family, sequence and bounds, then runs on the server thread.":
    "Проверяет соединение, семейство, последовательность и границы, затем выполняет в серверном потоке.",
  "One typed view frame with request correlation.":
    "Один типизированный кадр вида с привязкой к запросу.",
  "Client applies": "Клиент применяет",
  "Hops to the client thread, verifies the captured session, then applies the matching view.":
    "Переходит в клиентский поток, проверяет сохранённую сессию и применяет подходящий вид.",
  "next request": "следующий запрос",
  "Handshake": "Рукопожатие",
  "Nothing is accepted before it completes": "До его завершения ничего не принимается",
  "A failed bootstrap disconnects the peer.": "Неудачный бутстрап отключает собеседника.",
  "Bounded version and capability offer after join.":
    "Ограниченное предложение версии и возможностей после входа.",
  "Accepts the negotiated version and capability set.":
    "Принимает согласованные версию и набор возможностей.",
  "A pending handshake expires and its work is rejected.":
    "Ожидающее рукопожатие истекает, и его работа отклоняется.",
  "Capabilities": "Возможности",
  "At most 32 unique entries, each name at most 64 bytes.":
    "Не более 32 уникальных записей, каждое имя не длиннее 64 байт.",
  "Fail closed": "Отказ по умолчанию",
  "Unknown versions, malformed frames, stale sessions and out-of-sequence requests are dropped.":
    "Неизвестные версии, битые кадры, устаревшие сессии и запросы не по порядку отбрасываются.",
  "Frames": "Кадры",
  "Explicit families and operations, every one bounded": "Явные семейства и операции, каждая ограничена",
  "Body formats and bounds live in the pure engine `protocol/` package.":
    "Форматы тел и границы живут в чистом пакете движка `protocol/`.",
  "Version, family, operation, monotonic request ID, typed body.":
    "Версия, семейство, операция, монотонный ID запроса, типизированное тело.",
  "One typed view with metadata and request correlation.":
    "Один типизированный вид с метаданными и привязкой к запросу.",
  "Families": "Семейства",
  "control, memory, places, instructions, trading, debug, speech.":
    "control, memory, places, instructions, trading, debug, speech.",
  "Threads": "Потоки",
  "Dispatch hops onto the server thread; receivers hop to the client thread.":
    "Диспетчеризация переходит в серверный поток; получатели — в клиентский.",
  "Stale views": "Устаревшие виды",
  "A frame from an old connection session is ignored, never applied.":
    "Кадр из старой сессии соединения игнорируется и никогда не применяется.",
  "What the client may see": "Что может видеть клиент",
  "Synced data only, filtered on the server": "Только синхронизированные данные, отфильтрованные на сервере",
  "Client data": "Клиентские данные",
  "A screen, HUD or renderer never reads server-only state.":
    "Экран, HUD или рендерер никогда не читают серверное состояние.",
  "Synced entity data": "Синхронизированные данные сущности",
  "Food, XP level and creative mode arrive as `EntityDataAccessor`s.":
    "Еда, уровень опыта и креатив приходят как `EntityDataAccessor`.",
  "Menu snapshot": "Снимок меню",
  "`SnapshotBuilder` builds the state for the requester's own companion.":
    "`SnapshotBuilder` собирает состояние для компаньона самого запрашивающего.",
  "Operator tabs": "Вкладки оператора",
  "The brain log, prompt and perception text are filtered on the server.":
    "Лог мозга, промпт и текст восприятия фильтруются на сервере.",
  "Map view": "Вид карты",
  "At most 128 cells, 32 sites and 32 roads, never the full grid.":
    "Не более 128 клеток, 32 мест и 32 дорог, никогда не вся сетка.",
  "Inventory window": "Окно инвентаря",
  "A vanilla container menu, not a custom payload.": "Ванильное меню контейнера, а не свой пейлоад.",
  "Debug stream": "Отладочный поток",
  "Live views for the menu and the movement and action overlays":
    "Живые виды для меню, оверлея движения и оверлея действий",
  "Stream": "Поток",
  "A rejected frame closes that viewer's menu with a warning instead of escaping into the tick.":
    "Отклонённый кадр закрывает меню этого зрителя с предупреждением, а не утекает в тик.",
  "10-tick cadence": "Шаг в 10 тиков",
  "One open viewer per server tick in rotation; each keeps its ten-tick cadence.":
    "Один открытый экран за серверный тик по кругу; каждый сохраняет шаг в десять тиков.",
  "Subscribe and close": "Подписка и закрытие",
  "One typed request, and the same path a disconnect and a ten-tick sweep take.":
    "Один типизированный запрос и тот же путь, что у отключения и десятитиковой проверки.",
  "Movement overlay": "Оверлей движения",
  "The active task's work snapshot plus independent route obstacle cells.":
    "Снимок работы активной задачи плюс независимые клетки препятствий маршрута.",
  "Action overlay": "Оверлей действий",
  "Above each companion: task, thinking wait, hold or waiting reason, path, target and queue.":
    "Над каждым компаньоном: задача, ожидание или запрос модели, причина паузы или ожидания, путь, цель и очередь.",
  "The overlay switch resets per connection and is never saved.":
    "Переключатель оверлея сбрасывается на соединение и никогда не сохраняется.",
  "Bounded": "Ограничено",
  "Cells are capped, and an optional codec section keeps true per-status counts.":
    "Клетки ограничены, а необязательная секция кодека сохраняет настоящие счётчики по статусам."
});

/* ---- configuration and persistence ---- */
Object.assign(RU, {
  "Settings and saves that survive": "Настройки и сохранения, которые выживают",
  "Configuration and owner records are versioned, validated and protected. A failed write never destroys the previous file, and a format nobody can read stays read-only instead of being guessed at.":
    "Конфигурация и записи владельца версионированы, проверены и защищены. Неудачная запись никогда не уничтожает предыдущий файл, а формат, который никто не умеет читать, остаётся только для чтения, вместо того чтобы угадываться.",
  "Configuration": "Конфигурация",
  "Config": "Конфиг",
  "A key may be written as `env:NAME` so it never sits in a file.":
    "Ключ можно записать как `env:NAME`, чтобы он не лежал в файле.",
  "Server schema 32": "Схема сервера 32",
  "Tasks, agent, places, free time, chunk loading, build pace, logging.":
    "Задачи, агент, места, свободное время, загрузка чанков, темп стройки, логирование.",
  "Client schema 11": "Схема клиента 11",
  "Voice recognition and synthesis, provider maps, UI preferences.":
    "Распознавание и синтез речи, карты провайдеров, настройки интерфейса.",
  "Adjacent migrations": "Соседние миграции",
  "`ConfigMigration` steps from every supported version; its tests are the source of truth.":
    "`ConfigMigration` ведёт шаги от каждой поддерживаемой версии; его тесты — источник истины.",
  "Unknown and future": "Неизвестные и будущие",
  "Left untouched; server startup uses in-memory defaults.":
    "Остаются нетронутыми; сервер стартует со значениями по умолчанию в памяти.",
  "Unique backups": "Уникальные резервные копии",
  "A byte-exact `.vN.<id>.bak` before an atomic replacement.":
    "Байт-в-байт `.vN.<id>.bak` перед атомарной заменой.",
  "Extension fields": "Поля расширений",
  "`ConfigJson` preserves unknown fields through later saves.":
    "`ConfigJson` сохраняет неизвестные поля при последующих записях.",
  "Keys": "Ключи",
  "`env:NAME` is preferred; keys never appear in logs, URLs or toasts.":
    "`env:NAME` предпочтителен; ключи не попадают в логи, URL и тосты.",
  "Owner files": "Файлы владельца",
  "`<world>/friendai/` — one file per owner": "`<world>/friendai/` — один файл на владельца",
  "Memory, profile, goals, free time, routines, places, placements, knowledge, trading and skills.":
    "Память, профиль, цели, свободное время, рутины, места, постройки, знания, торговля и навыки.",
  "Lazy load, debounced flush, atomic replace, `.bak` on corruption.":
    "Ленивая загрузка, отложенная запись, атомарная замена, `.bak` при повреждении.",
  "One writer": "Один писатель",
  "A single bounded writer is borrowed by every store and closed once.":
    "Единственный ограниченный писатель берётся всеми хранилищами и закрывается один раз.",
  "Typed status": "Типизированный статус",
  "Failure and read-only reasons carry no paths, values or exception text.":
    "Причины отказа и «только чтение» не содержат путей, значений и текста исключений.",
  "Unsupported versions": "Неподдерживаемые версии",
  "Read-only and never overwritten, even when the backup succeeds.":
    "Только для чтения и никогда не перезаписываются, даже если копия удалась.",
  "Independent revisions": "Независимые ревизии",
  "Every record has its own format version and revision.":
    "У каждой записи своя версия формата и ревизия.",
  "Corrupt file": "Повреждённый файл",
  "Backed up, then the original stays read-only.": "Копируется, после чего оригинал остаётся только для чтения.",
  "What lives where": "Что где лежит",
  "World save, owner books, game directory": "Сохранение мира, книги владельца, каталог игры",
  "Locations": "Расположения",
  "Diagnostics are not a store: each world's `friendai/logs/` is written, rotated and pruned.":
    "Диагностика — не хранилище: `friendai/logs/` каждого мира пишется, ротируется и чистится.",
  "World save": "Сохранение мира",
  "The companion entity, its inventory and hunger, anchors and the carry record.":
    "Сущность компаньона, её инвентарь и голод, якоря и запись переноса.",
  "Owner books and the conversation transcript.": "Книги владельца и стенограмма разговоров.",
  "Server and client settings.": "Настройки сервера и клиента.",
  "Speech models and voices, pinned by revision, size and SHA-256.":
    "Модели и голоса речи, закреплённые ревизией, размером и SHA-256.",
  "The diagnostics tree, described on the Logging page.":
    "Дерево диагностики, описано на странице логирования.",
  "Rules for changing it": "Правила изменения",
  "A schema change is a product decision": "Смена схемы — продуктовое решение",
  "Existing saves must keep loading, or the maintainer decides otherwise.":
    "Существующие сохранения должны продолжать загружаться, или мейнтейнер решает иначе.",
  "Bump the format": "Поднимите формат",
  "And the mod version, in the same change.": "И версию мода, в том же изменении.",
  "Test the chain": "Проверьте цепочку",
  "Every supported older version, plus defaults for new fields.":
    "Каждая поддерживаемая старая версия плюс значения по умолчанию для новых полей.",
  "Never guess": "Не угадывайте",
  "Older and future record formats are unsupported and untouched.":
    "Старые и будущие форматы записей неподдерживаемы и не трогаются.",
  "Stay bounded": "Держите границы",
  "8 MiB read and write limits, capped collections, eviction.":
    "Лимиты чтения и записи 8 МиБ, ограниченные коллекции, вытеснение.",
  "Update the table": "Обновите таблицу",
  "The persistence table in `ARCHITECTURE.md` moves with the code.":
    "Таблица хранения в `ARCHITECTURE.md` движется вместе с кодом."
});

/* ---- build, CI and release ---- */
Object.assign(RU, {
  "Build, gates and release": "Сборка, шлюзы и релиз",
  "What runs on your machine, what runs on a pull request, and what a tag has to satisfy. Java 25 is required; the first build downloads Minecraft and takes minutes.":
    "Что запускается у вас, что на pull request и что должен выполнить тег. Нужна Java 25; первая сборка скачивает Minecraft и занимает минуты.",
  "Local commands": "Локальные команды",
  "The ones used while working": "Те, что нужны в работе",
  "Only one Gradle run per checkout at a time: builds share a lock and the `run/` directory.":
    "Только один запуск Gradle на checkout: сборки делят лок и каталог `run/`.",
  "Both unit suites; add `--tests '<pattern>'` for one group.":
    "Оба юнит-набора; добавьте `--tests '<pattern>'` для одной группы.",
  "Compile every source set, package and inspect the jar; refreshes `test-builds/`.":
    "Компилирует все сорсеты, пакует и проверяет jar; обновляет `test-builds/`.",
  "One class glob, one server boot, under a minute.":
    "Один глоб класса, один запуск сервера, меньше минуты.",
  "Formats only your files; the bare form is forbidden in a shared checkout.":
    "Форматирует только ваши файлы; голый вызов запрещён в общем checkout.",
  "./gradlew exportTestJar and deployTestJar": "./gradlew exportTestJar и deployTestJar",
  "Refresh the built jar, or copy it to `TEST_BUILD_PATH`.":
    "Обновляет собранный jar или копирует его в `TEST_BUILD_PATH`.",
  "The full gate. CI runs it; agents run the covering group instead.":
    "Полный шлюз. Его запускает CI; агенты запускают покрывающую группу.",
  "CI jobs": "Задачи CI",
  "Every pull request and every push to main": "Каждый pull request и каждый пуш в main",
  "The required check is `CI gate`, and it requires every job below.":
    "Обязательная проверка — `CI gate`, и она требует все задачи ниже.",
  "Links, anchors and table shapes in the guides.": "Ссылки, якоря и форма таблиц в руководствах.",
  "Formatting": "Форматирование",
  "`spotlessCheck` over every Java file.": "`spotlessCheck` по всем Java-файлам.",
  "Both suites, with a counted summary.": "Оба набора с подсчитанной сводкой.",
  "Game tests": "GameTest-тесты",
  "Six shards, one class per server, logs uploaded on failure.":
    "Шесть шардов, один класс на сервер, логи загружаются при падении.",
  "Build mod jar": "Сборка jar мода",
  "Assemble, verify and upload the artifact.": "Собрать, проверить и загрузить артефакт.",
  "A tag, a jar and a checksum": "Тег, jar и контрольная сумма",
  "Tagging, merging and publishing are the maintainer's decision, never an agent's.":
    "Теги, слияния и публикация — решение мейнтейнера, никогда не агента.",
  "The single source of truth in `gradle.properties`.":
    "Единственный источник истины в `gradle.properties`.",
  "Tag": "Тег",
  "`vX.Y.Z` must equal `mod_version`.": "`vX.Y.Z` должен совпадать с `mod_version`.",
  "Guard rails": "Ограждения",
  "The tag must sit on `origin/main` and point at a commit with a green CI run.":
    "Тег должен стоять на `origin/main` и указывать на коммит с зелёным прогоном CI.",
  "Artifact": "Артефакт",
  "One jar plus `friendai-X.Y.Z.jar.sha256`.": "Один jar плюс `friendai-X.Y.Z.jar.sha256`.",
  "Dry run": "Пробный прогон",
  "Dispatch the workflow with `dry_run: true` to build and verify without publishing.":
    "Запустите воркфлоу с `dry_run: true`, чтобы собрать и проверить без публикации.",
  "Check script": "Проверочный скрипт",
  "`scripts/check-release.sh vX.Y.Z` checks the version, tag, jar name and metadata.":
    "`scripts/check-release.sh vX.Y.Z` проверяет версию, тег, имя jar и метаданные.",
  "Versioning": "Версионирование",
  "One bump per task, sized by the largest change": "Один подъём версии на задачу, по самому крупному изменению",
  "Versions": "Версии",
  "While the major version is 0, a breaking change bumps MINOR instead of MAJOR.":
    "Пока мажорная версия 0, ломающее изменение поднимает MINOR, а не MAJOR.",
  "A fix, a tweak, a translation or a dependency patch.":
    "Исправление, мелочь, перевод или патч зависимости.",
  "A feature, a skill, a setting or a provider preset.":
    "Фича, навык, настройка или пресет провайдера.",
  "No bump": "Без подъёма",
  "docs, ci, test, style, chore and pure refactor changes.":
    "Изменения docs, ci, test, style, chore и чистый рефакторинг.",
  "One player-facing line per shipped change, in the same commit.":
    "Одна строка для игрока на каждое поставляемое изменение, в том же коммите.",
  "Pre-1.0": "До 1.0",
  "Moving to 1.0.0 is the maintainer's call.": "Переход на 1.0.0 — решение мейнтейнера."
});

/* ---- technical labels that still read as words ---- */
Object.assign(RU, {
  "Unit tests": "Юнит-тесты",
  "Release": "Релиз",
  "100 ticks": "100 тиков"
});

Object.assign(RU, {
  "Bring more of the item in the owner's main hand from carried stock, containers or nearby ground, asking before crafting a shortfall.": "Принести ещё предмет из основной руки владельца из сумки, контейнеров или с земли, сначала спросив перед изготовлением недостающего.",
  "Ask the owner for a missing item and wait for their real drop or inventory handover.": "Попросить у владельца недостающий предмет и дождаться его реальной передачи из рук или выпадения.",
  "Sort nearby chests and barrels by item group, merging partial stacks without losing items.": "Разложить ближайшие сундуки и бочки по группам предметов, объединяя неполные стопки без потерь.",
  "Walk through a door to the owner, close it behind and guard the room while the owner stays inside.": "Пройти через дверь к владельцу, закрыть её за собой и охранять комнату, пока владелец внутри.",
  "Replant a felled tree's sapling on safe dirt.": "Посадить саженец срубленного дерева на подходящую землю.",
  "Feed a carried compostable item into a nearby composter.": "Положить принесённый компостируемый предмет в ближайший компостер.",
  "Collect laid eggs within reach.": "Собрать снесённые яйца в пределах досягаемости.",
  "Strip a log the companion placed itself, returning the stripped item on cancel.": "Окорить бревно, поставленное самим компаньоном, вернув окорированный предмет при отмене.",
  "Follow the recorded cave descent back to the surface using natural blocks only.": "Пройти по записанному спуску в пещеру обратно на поверхность, используя только природные блоки.",
  "Report a bounded local terrain reading: biome, water, cave, descent and slope hints.": "Кратко описать рядом находящуюся местность: биом, воду, пещеру, спуск и уклон.",
  "Remember a nearby cave or ore sighting for a later route.": "Запомнить замеченную рядом пещеру или руду для последующего маршрута.",
  "List remembered sightings with distance and status.": "Показать запомненные находки с расстоянием и статусом.",
  "Walk the owner back to a remembered sighting and report found, disproved or unreachable.": "Отвести владельца к запомненной находке и сообщить, найдена она, опровергнута или недостижима.",
  "List the owner's recent death places.": "Показать недавние места гибели владельца.",
  "Forget one of the owner's recorded death places.": "Забыть одно из записанных мест гибели владельца.",
  "Guide the owner back to a recent death place.": "Отвести владельца к недавнему месту его гибели.",
  "Build a compact cobblestone generator from carried lava and water buckets or ice, wall blocks and a pickaxe, then collect real cobblestone.": "Построить компактный генератор булыжника из ведер лавы и воды или льда, блоков для стен и кирки, затем собрать настоящий булыжник."
});
