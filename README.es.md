# Friendai

[English](README.md) · [Русский](README.ru.md) · [Українська](README.uk.md) · [Deutsch](README.de.md) · [Français](README.fr.md) · **Español** · [Português (Brasil)](README.pt-BR.md) · [简体中文](README.zh-CN.md)

![Minecraft 26.3](https://img.shields.io/badge/Minecraft-26.3-62B47A)
![Fabric](https://img.shields.io/badge/Fabric-Loader-DBB69C)
![Java 25](https://img.shields.io/badge/Java-25-ED8B00)
![Version](https://img.shields.io/badge/version-0.506.0-blue)
![MIT](https://img.shields.io/badge/License-MIT-blue)

<img src="src/main/resources/assets/friendai/icon.png" alt="Icono de Friendai" width="128" align="right">

Un mod de Fabric de código abierto que añade un compañero con IA a Minecraft. Háblale por el chat o con la voz y te seguirá, recogerá objetos, irá a lugares y picará bloques por ti.

> «Friendai, mine 10 logs» — el compañero responde en el chat, va hasta los árboles, los tala, recoge lo que cae y te informa.

## Contenido

- [Qué puede hacer](#qué-puede-hacer)
- [Requisitos](#requisitos)
- [Inicio rápido](#inicio-rápido)
- [Configurar un proveedor](#configurar-un-proveedor)
- [Voz](#voz)
- [Objetivos y planificación](#objetivos-y-planificación)
- [Comercio](#comercio)
- [Conocimiento de recursos y búsqueda](#conocimiento-de-recursos-y-búsqueda)
- [Idiomas](#idiomas)
- [Actualizaciones de la configuración](#actualizaciones-de-la-configuración)
- [Modo creativo](#modo-creativo)
- [Descarga y versiones](#descarga-y-versiones)
- [Compilación](#compilación)
- [Contribuir](#contribuir)
- [Pantalla de ajustes](#pantalla-de-ajustes)
- [Registros](#registros)
- [Rutinas](#rutinas)
- [Viaje por portal](#viaje-por-portal)
- [Recuperación de memoria](#recuperación-de-memoria)

## Qué puede hacer

| Área | Qué hace el compañero |
|---|---|
| Seguir y quedarse | Sigue a una distancia de caminata, se queda donde se le indica, camina hasta un punto y vuelve. |
| Recoger y entregar | Recoge lo que cae, toma objetos de contenedores que ha revisado y te entrega objetos. |
| Picar y construir | Pica una cantidad contada de un tipo de bloque, tala un árbol en pie, coloca planos y construye escaleras. |
| Explorar | Mira a su alrededor, busca un recurso en un área delimitada y se desplaza por agua y cuevas. |
| Luchar | Te protege, ataca a mobs hostiles y se retira o come cuando está herido. |
| Seguir trabajando | Carga los chunks a su alrededor, sobrevive a un reinicio y retoma su última tarea. |
| Recordar | Guarda recuerdos, lugares, avistamientos de recursos, objetivos y notas de comercio por propietario. |
| Hablar | Responde en el chat o con la voz, y puede decir sus respuestas con una voz local o en la nube. |

## Requisitos

- Minecraft **26.3**
- [Fabric Loader](https://fabricmc.net/) y [Fabric API](https://modrinth.com/mod/fabric-api)
- Java **25**
- Opcional: [Mod Menu](https://modrinth.com/mod/modmenu) y [YACL](https://modrinth.com/mod/yacl) para la pantalla de ajustes dentro del juego. Sin ellos el mod funciona y los ajustes se editan en los archivos de configuración.

El mod debe estar instalado tanto en el cliente como en el servidor (el servidor integrado del modo un jugador cuenta).

## Inicio rápido

1. Instala el mod y configura un proveedor (ver más abajo).
2. En un mundo, ejecuta `/friendai summon`. Tu compañero aparece a tu lado.
3. Háblale:
   - en el chat con un prefijo: `@ come here`
   - en el chat por su nombre: `Friendai, mine 10 logs` o `Friendai, chop the tree next to me`
   - con la voz: mantén **V** (pulsar para hablar, se puede reasignar en Controles) y habla.
4. `/friendai stop` cancela lo que está haciendo, `/friendai dismiss` lo despide, `/friendai status` muestra el proveedor y la tarea actual.

Los mismos controles están en el **menú de pausa (Esc)**: el icono del compañero junto al icono de informar de un fallo abre una pantalla para invocar, despedir y detener a tu compañero y ver su tarea actual y las tareas recientes. Los operadores también tienen el registro del cerebro (mensajes, llamadas a herramientas, errores) y herramientas de depuración: lo que ve el compañero, su prompt actual, un mensaje manual y una ejecución manual de herramientas.

Qué puede hacer: seguirte, quedarse, ir a un punto, recoger objetos, darte objetos, mirar a su alrededor, mostrar su inventario, detenerse y picar N bloques de un tipo.

El compañero mantiene cargados los chunks a su alrededor, así que sigue trabajando cuando te alejas, y retoma su última posición tras reiniciar el servidor. `companion.chunkLoading.radius` define cuántos chunks a su alrededor siguen activos (0–4); el valor predeterminado de 1 mantiene activa un área de 3×3 dentro de un área cargada de 5×5, y la dimensión en sí sigue activa. Desactívalo con `companion.chunkLoading.enabled` en `config/friendai-server.json`.

## Actualizaciones de la configuración

Los archivos de configuración antiguos compatibles se actualizan automáticamente: los esquemas del servidor de 3–31 a 32 y los esquemas del cliente de 1–10 a 11. Se conservan los perfiles de proveedor, las claves de API, los modelos, los dispositivos y los ajustes explícitos; los campos nuevos reciben valores predeterminados validados. Los ajustes renombrados se convierten de forma explícita. Los campos de extensión desconocidos sobreviven a las actualizaciones y a los guardados posteriores, incluidas las reglas de enrutamiento reordenadas. Si varias entradas de array editadas llevan campos adicionales y su identidad se vuelve ambigua, se rechaza el guardado en lugar de adivinar a qué entrada pertenecen esos campos; edita ese archivo directamente con el juego o el servidor detenido.

Antes de reemplazar, el mod valida el resultado y guarda los bytes originales exactos junto al archivo como `<filename>.v<old-version>.<unique-id>.bak`. Ninguna actualización sobrescribe las copias de seguridad. Las escrituras usan reemplazo atómico; los archivos de configuración están limitados a 8 MiB. Si falla una actualización, una copia de seguridad o un reemplazo, el original queda intacto y de solo lectura mientras se usan los valores predeterminados en memoria. Corrige el problema y vuelve a abrir la pantalla de ajustes del servidor o reinicia el juego o el servidor para reintentar.

Los formatos desconocidos, sin versión y futuros nunca se adivinan ni se degradan. Usa la versión del mod correspondiente, o guarda una copia de seguridad y reemplaza el archivo deliberadamente. Para restaurar una copia de una actualización, detén antes el juego o el servidor y usa una versión del mod que entienda el esquema de esa copia. Las copias contienen las mismas credenciales que el original; protégelas como proteges la configuración. Los registros de propietario y las partidas guardadas usan sus propias reglas de persistencia.

## Pantalla de ajustes

Con [Mod Menu](https://modrinth.com/mod/modmenu) y [YACL](https://modrinth.com/mod/yacl) instalados, **Mod Menu → Friendai** abre la pantalla de ajustes. Ambos son opcionales: sin ellos el mod funciona igual, y todos los ajustes se leen de `config/friendai-server.json` y `config/friendai-client.json`, que editas a mano y aplicas con `/friendai reload` o reiniciando.

La pantalla se divide en pestañas: Provider, Companion, Chat, Planning, Tasks, World, Logs, Trading, Resources, Free time, Memory, Mining, Display y Voice, con la pestaña **Search and profiles** primera. Un cliente que no puede editar los ajustes del servidor recibe una sola pestaña Server con el texto «Estos ajustes se configuran en el servidor.» en lugar de las pestañas del servidor.

La pantalla se maneja solo con teclado: Tab y Shift+Tab recorren el campo de búsqueda, el interruptor Basic/Advanced, la barra de pestañas y cada opción, y Enter activa el control enfocado. Los diseños se comprueban en los ocho idiomas de la interfaz al mayor tamaño de GUI; si un tooltip se corta en una ventana muy pequeña, el mismo texto está en `architecture/settings-inventory.md`.

La mayoría de las opciones llevan un tooltip con el valor predeterminado y el rango admitido. Reset devuelve una opción a su valor predeterminado; Cancel y Undo descartan toda la edición. `architecture/settings-inventory.md` lista cada campo con su valor predeterminado, límite, clave de pantalla y si tiene tooltip.

La pestaña **Search and profiles** contiene el campo de búsqueda, el interruptor Basic/Advanced y los controles de perfiles e importación/exportación, así que limpiar un filtro siempre está a un clic. La búsqueda reduce cada pestaña de ajustes a las opciones cuya etiqueta, tooltip o clave contiene todas las palabras escritas, en el idioma de interfaz que uses, sin distinguir mayúsculas ni acentos; Basic oculta claves, URLs, presupuestos, radios e internos, y Advanced lo muestra todo. Hay tres restablecimientos, y cada uno solo cambia el borrador hasta pulsar Save: el botón de restablecer de una fila devuelve esa opción, **Reset this category** en la parte superior de una pestaña devuelve todos los ajustes de esa pestaña, y **Reset everything** en la parte superior de la primera pestaña de ajustes devuelve todos los ajustes de la pantalla.

## Registros

El servidor escribe un registro duradero de lo que hizo el compañero: un objeto JSON por línea con nivel, categoría, id de secuencia y un enlace `cause` al registro que lo inició, para que un fallo se pueda seguir hasta el turno que lo causó. Cada mundo conserva su propio árbol, `server/<date>/` y `owners/<uuid>/<date>/` bajo `<world>/friendai/logs/`, así dos partidas nunca se mezclan y el compañero de un mundo no puede buscar en otro. Los registros propios del cliente quedan en `<gameDir>/logs/friendai/client/`, junto a un `index.jsonl` que nombra el mundo de cada sesión de juego. El árbol del cliente recibe diagnósticos de voz (`speech.stream`, `speech.play`, `speech.drop`, `speech.error`) solo con metadatos de flujo y duración, nunca texto hablado ni claves de proveedor. En cada árbol hay un resumen legible `.md` y un `README.md`.

El árbol del mundo está dentro de la partida: `saves/<world>/friendai/logs` en la carpeta que usa el lanzador, y `<server directory>/<level-name>/friendai/logs` en un servidor dedicado. La raíz compartida `<gameDir>/logs/friendai` guarda los registros del cliente y el índice de mundos. Con el lanzador oficial la carpeta del juego es `%APPDATA%\.minecraft` en Windows y `~/Library/Application Support/minecraft` en macOS; los lanzadores por instancia la mantienen dentro de la instancia, por ejemplo `%APPDATA%\ModrinthApp\profiles\<profile>` o `%APPDATA%\PrismLauncher\instances\<instance>`. **Open log folder** y `/friendai logs path` imprimen la ruta exacta del mundo, que es la respuesta fiable cuando un modpack usa un directorio personalizado.

En Windows, encuentra los resúmenes recientes de sesiones del propietario en un perfil de Modrinth con PowerShell (sustituye `<profile>` y `<uuid>`; mantén la ruta entre comillas si el nombre del perfil tiene espacios):

```powershell
$ownerLogs = Join-Path $env:APPDATA 'ModrinthApp\profiles\<profile>\saves\<world>\friendai\logs\owners\<uuid>'
Get-ChildItem $ownerLogs -Recurse -File -Include *.md,*.jsonl |
    Sort-Object LastWriteTime -Descending |
    Select-Object -First 10 FullName, LastWriteTime, Length
Get-Content (Get-ChildItem $ownerLogs -Recurse -File -Filter *.md |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1 -ExpandProperty FullName)
```

El archivo `.md` es un resumen legible; usa su `.jsonl` correspondiente para los registros crudos. `/friendai logs path` y **Copy log path** son autoritativos cuando un lanzador usa un directorio de juego no predeterminado, y ambos apuntan al árbol del mundo actual en lugar de a la raíz compartida.

La categoría de ajustes **Logs** (o `logging` en `friendai-server.json`) elige el nivel de detalle: `off` no escribe nada a disco, `normal` (predeterminado) registra metadatos, `detailed` añade cuerpos de prompt, respuesta y resultado de herramientas tras la redacción, y `trace` añade detalle por paso. También controla las categorías, los límites de tamaño por archivo y totales, los días de retención y si se escriben resúmenes. Los secretos configurados se sustituyen por `***` antes de escribirse.

Dentro del juego, **Open log folder** y **Copy log path** están en la categoría Logs y en la pestaña Log del menú del compañero, junto con **Pause** para la vista en vivo. En un jugador los botones abren la carpeta del mundo actual; en el menú o en un servidor dedicado abren el árbol propio del cliente, porque esta máquina nunca tiene los archivos del servidor. `/friendai logs path` imprime la ruta del mundo para el operador, `/friendai logs level <off|normal|detailed|trace>` lo cambia en vivo, `/friendai logs prune` aplica la retención ahora, y `/friendai logs export` escribe el paquete de `/friendai diagnose` con la ruta de los logs en su resumen. El propio compañero puede buscar en los archivos duraderos con `logs_search` (solo propietario) tras un fallo.

## Modo creativo

Abre la pantalla del compañero desde el menú de pausa y activa **Creative** en la pestaña Control. Está desactivado de forma predeterminada. El propietario de un servidor dedicado debe ser operador para activarlo; en el modo un jugador, el dueño del mundo puede activarlo incluso con los trucos desactivados. El propietario puede desactivarlo en cualquier momento, y la preferencia sobrevive a despedir al compañero, volver a invocarlo y recargar el mundo.

En el modo creativo el compañero ignora el daño y el hambre normales, puede volar a través de las colisiones, rompe al instante los bloques permitidos sin generar los drops normales y no consume materiales de construcción. Las reglas de protección siguen aplicándose. Usa la herramienta `create_item`, exclusiva del propietario, para entregar objetos registrados con sus componentes predeterminados al compañero o a un propietario cercano; la entrega se detiene al alcanzar la capacidad del inventario de destino e informa de lo que quede. `fly_to` sigue una ruta delimitada a través de chunks cargados.

La herramienta `execute_command`, exclusiva del propietario, acepta una lista blanca limitada de acciones de juego: teletransportar al compañero, cambiar o consultar la hora y el clima, dar objetos al propietario, aplicar o quitar efectos al compañero y encantar el objeto que el propietario tiene en la mano. El propietario debe estar conectado y mantener el permiso normal de comandos cuando se ejecuta un comando. La activación en modo un jugador con los trucos desactivados no concede permiso de comandos. La herramienta rechaza `execute`, `function`, `schedule`, otras raíces de comandos y objetivos de jugador distintos del propietario. Desactivar el modo creativo cancela el trabajo creativo en cola y restaura las reglas de movimiento, hambre y daño de supervivencia; los objetos ya creados permanecen en los inventarios.

## Configurar un proveedor

Abre **Mod Menu → Friendai → Provider**, o edita `config/friendai-server.json`. En un servidor dedicado edita el archivo y ejecuta `/friendai reload`.

| Id. de preset | Servicio | Notas |
|---|---|---|
| `openai` | OpenAI | API Responses |
| `anthropic` | Anthropic | |
| `gemini` | Google Gemini | |
| `openrouter` | OpenRouter | una clave para muchos modelos |
| `deepseek` | DeepSeek | |
| `groq` | Groq | modelos alojados rápidos |
| `mistral` | Mistral | |
| `xai` | xAI | |
| `together` | Together AI | |
| `fireworks` | Fireworks AI | |
| `cerebras` | Cerebras | |
| `github_models` | GitHub Models | token de GitHub |
| `openai_compat` | Cualquier endpoint compatible con OpenAI (LM Studio, vLLM, …) | `baseUrl` es obligatorio |
| `ollama` | Ollama (API nativa) | sin clave de API |
| `opencode_zen` | OpenCode Zen | enruta por nombre de modelo |
| `opencode_go` | OpenCode Go | enruta por nombre de modelo |
| `command_code` | Command Code | enruta por nombre de modelo |

Mantén las claves de API fuera del archivo haciendo referencia a una variable de entorno:

| Si quieres… | Elige |
|---|---|
| Gratis y local, sin clave | `ollama` |
| Una clave para muchos modelos | `openrouter` |
| Respuestas alojadas rápidas | `groq` |
| Buen uso de herramientas | `anthropic` u `openai` |
| Reconocimiento de voz | `google`, `deepgram`, `openai` o `groq` |
| Síntesis de voz | `google`, `elevenlabs` u `openai` |

```json
"apiKey": "env:ANTHROPIC_API_KEY"
```

La clave nunca se escribe en los registros ni en el chat. «Probar conexión» en la pantalla de ajustes comprueba que el proveedor responde y que el modelo admite llamadas a herramientas.

## Voz

Mantén **V** para hablar. Abre **Ajustes → Voz → Reconocimiento** y elige dónde se convierte el habla en texto:

- **Local (Whisper, sin conexión)** — [whisper.cpp](https://github.com/ggerganov/whisper.cpp) ejecuta uno de los modelos `tiny`, `base` o `small` en tu CPU, sin coste. Pulsa **Descargar modelo**; los modelos se guardan en `<game dir>/friendai/models/`.
- **OpenAI (de pago)** — una API de transcripción compatible con OpenAI (`gpt-transcribe` de forma predeterminada). La URL base puede apuntar a cualquier servidor compatible con OpenAI, incluido uno local, que no necesita clave.
- **Groq (de pago)** — la misma API a través de Groq (`whisper-large-v3` de forma predeterminada).
- **Google Cloud Speech-to-Text (de pago)** — una clave y un idioma; la grabación se envía como LINEAR16.
- **Deepgram (de pago)** — una clave, un modelo y un idioma opcional.
- **Yandex SpeechKit (de pago)** — una clave de API, el id de la carpeta en la nube y una etiqueta de idioma concreta.

La transcripción se envía al servidor como un mensaje de chat. El reconocimiento local mantiene el audio en tu máquina; un proveedor en la nube sube la grabación, y solo mientras ese proveedor está seleccionado.

Tanto el chat escrito como el pulsar para hablar solo llegan a un compañero en la misma dimensión dentro del radio de audición del servidor (64 bloques de forma predeterminada, `chat.hearingRadius`). A mayor distancia el compañero no te oye ni responde, y lo dice en lugar de quedarse en silencio.

### Salida de voz

El compañero también puede decir sus respuestas en voz alta. La síntesis está desactivada de forma predeterminada; activa **Decir respuestas en voz alta** en **Ajustes → Voz → Síntesis** y elige un proveedor:

- **Local (gratis, sin conexión)** — [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) ejecuta una voz de Piper en tu CPU. Se ofrecen cinco voces: Irina y Dmitri (ruso), Lessac y LibriTTS-R (inglés) y Alba (inglés británico). Elige una y pulsa **Descargar voz**; las voces se guardan en `<game dir>/friendai/models/tts/` (unos 67–82 MB cada una). Los sistemas en ruso reciben Irina, todos los demás Lessac. Cada voz tiene su propia licencia, mostrada bajo el desplegable: los archivos de modelo son en su mayoría MIT, la voz LibriTTS-R es CC BY 4.0 y los términos de los datos de entrenamiento varían.
- **OpenAI (de pago)** — la API de voz de OpenAI con una clave, una voz y una velocidad. La URL base puede apuntar a cualquier servidor compatible con OpenAI, incluido uno local, que no necesita clave.
- **Google Cloud Text-to-Speech (de pago)** — una clave, una voz, un idioma y una velocidad; el audio llega como LINEAR16.
- **ElevenLabs (de pago)** — la API de texto a voz de ElevenLabs; una clave, un id de voz y una velocidad.
- **Yandex SpeechKit (de pago)** — una clave de API, el id de la carpeta en la nube, una voz, una etiqueta de idioma, una velocidad y salida PCM a 16 kHz.

Solo el texto de la respuesta sale de tu máquina, y solo con la síntesis en la nube; las voces locales nunca lo envían a ningún sitio. Con el reconocimiento en la nube solo sale la grabación. Las claves están del lado del cliente en ambas direcciones: viven en la configuración del cliente, pueden referenciar una variable de entorno (`env:OPENAI_API_KEY`), viajan solo en una cabecera HTTP y nunca aparecen en los registros, el chat ni los mensajes de error. Friendai nunca reintenta automáticamente una solicitud de pago.

El volumen, el dispositivo de salida, la duración máxima de una frase hablada y decir en voz alta las respuestas dirigidas a otros jugadores están en la misma pantalla. **La voz viene del compañero** está activado de forma predeterminada: cada respuesta suena desde la posición del compañero, se desplaza a la izquierda o a la derecha según giras y se atenúa con la distancia hasta quedar en silencio en el radio de audición. Desactívalo para oír las respuestas centradas y a volumen completo. **Probar voz** dice una frase de ejemplo. Pulsar para hablar o la tecla **Dejar de hablar** (sin asignar de forma predeterminada; configúrala en Controles) corta una respuesta.

## Conocimiento de recursos y búsqueda

El servidor mantiene un atlas de recursos separado para cada propietario en `<world>/friendai/knowledge/<owner-uuid>.json`. Solo registra ubicaciones de bloques después de que el compañero tenga una línea de visión despejada o confirme su propia rotura de minería exitosa. Los recuentos son observaciones históricas; un sitio recordado puede estar cubierto o agotado, así que `known_resources` informa de la antigüedad y la incertidumbre y nunca promete que el recuento antiguo siga disponible. Las consultas usan solo pruebas guardadas y no cargan chunks.

El contenido de los contenedores se almacena en caché solo después de que el compañero abra un contenedor durante una comprobación o transferencia autorizada. `obtain_item` puede usar una instantánea reciente de la misma dimensión a 16 bloques o menos para elegir un cofre como origen, y luego abre ese contenedor y verifica el contenido real antes de tomar objetos. Un contenedor cerrado nunca se inspecciona durante el descubrimiento.

`search_resource` permite a un jugador de confianza solicitar una búsqueda delimitada. El compañero elige puntos de vista deterministas en la superficie e informa de un recurso solo tras verlo directamente. No deduce una veta de mineral oculta a partir del terreno. `strategy=mine` puede usar la ruta de minería protegida existente cuando hay un pico duradero adecuado disponible; las antorchas son opcionales y solo iluminan el camino mientras cava. `strategy=cave` exige un corredor de visión al aire libre, recientemente observado y sin obstáculos, que descienda por una entrada hasta una pared interior visible; sin esa prueba se niega a partir. La prueba de la entrada es transitoria, está limitada al propietario, caduca a los cinco minutos y no revela recursos por sí misma. Una solicitud repetida reutiliza el presupuesto guardado solo mientras una sesión interrumpida del mismo propietario, la misma dimensión y el mismo objetivo siga siendo reciente y haya comenzado en el mismo lugar. Una búsqueda guardada al recargar el mundo continúa desde su propio punto de control en lugar de empezar de nuevo; la desconexión del propietario la interrumpe.

La política de búsqueda está en `tasks.resources` de `config/friendai-server.json`: las búsquedas locales usan 64 bloques y 2.400 ticks de forma predeterminada. Las expediciones están activadas de forma predeterminada y requieren la carga de chunks del compañero; `allowExpeditions` en false las prohíbe. Retienen como máximo el ticket de chunk del siguiente tramo; con la carga de chunks desactivada, el compañero se detiene en su frontera cargada actual. El atlas, la cobertura y los rastros ejecutados están limitados al propietario y acotados.

## Objetivos y planificación

Para un objetivo con varias partes («construye una casa y trae hierro») el compañero registra un objetivo con la forma en que sabrá que está terminado, y el objetivo sobrevive a planes, fallos, muerte y reinicios. Sigue trabajando en él a través de la cola de tareas, lee los hechos de cada tarea terminada (objetos ganados y perdidos, lo que sigue sin cumplirse) y, cuando falla un paso, obtiene un diagnóstico y un remedio que aún no ha probado. Tras unos cuantos intentos de arreglo fallidos se detiene y te pregunta qué se lo impide.

Una solicitud compleja, una petición explícita de plan, un plan con problemas, un objetivo pendiente sin trabajo en cola o un turno de tiempo libre se redacta primero mediante una llamada aparte al planificador que devuelve un plan validado; el plan se pone en cola con tu nivel de acceso y nunca puede usar una herramienta que tú no puedas usar. El planificador se consulta como máximo una vez por turno, antes de que responda el modelo, y nunca después de que el modelo haya puesto su propio plan en cola. Los ajustes están en `agent` de `config/friendai-server.json`:

| Ajuste | Valor predeterminado | Significado |
|---|---|---|
| `toolRouting` | `true` | Enviar al modelo solo las familias de herramientas que necesita una solicitud; puede desbloquear más con `request_tools`. |
| `initiative` | `assistive` | `passive` nunca empieza por su cuenta; `assistive` empuja a un compañero inactivo hacia un objetivo sin terminar e inicia su propio tiempo libre tras la espera; `autonomous` inicia ese trabajo de tiempo libre por sí mismo tras como máximo dos minutos de inactividad en lugar de preguntar qué hacer (si el tiempo libre o el inicio inactivo están desactivados, solo pregunta). El tiempo libre se configura aparte en `freeTime`. |
| `maxReplans` | `3` | Replanificaciones por objetivo antes de que el compañero pida ayuda (0–10). |
| `goalTickSec` | `30` | Segundos entre empujones hacia un objetivo sin terminar (10–600). |
| `promptBudget` | `24000` | Presupuesto de caracteres del prompt del sistema; `0` significa ilimitado. |
| `planner` | ninguno | Nombre de un perfil para la planificación; vacío usa el perfil activo. |
| `plannerMode` | `auto` | `auto` planifica un pedido complejo o pedido explícitamente, un plan con problemas, un objetivo pendiente y un turno de tiempo libre; `off` no consulta al planificador por ningún motivo, y el tiempo libre usa su alternativa determinista; `always` consulta por cada pedido accionable (para diagnóstico). |
| `plannerRetries` | `2` | Envíos totales al planificador (1–4). Un plan rechazado por malformado pero corregible recibe un único envío correctivo acotado con el error exacto de validación; un plan con un bloqueo real o truncado no se reenvía. Un fallo de transporte dentro de un envío lo sigue reintentando la capa HTTP. |
| `plannerTimeoutSec` | `400` | Un plazo para toda la consulta al planificador, reintentos incluidos (5–600). El planificador tiene su propio presupuesto HTTP, así que puede durar más que `brain.requestTimeoutSec`. |

## Rutinas

Pide un horario en el chat, por ejemplo «cada mañana alimenta a las vacas y tala diez troncos». El compañero guarda una rutina por propietario: un nombre, una fase de tiempo del juego (`morning`, `day`, `evening`, `night`) o un intervalo en minutos de juego, y de uno a ocho pasos hechos con herramientas existentes. `list_routines` muestra la próxima hora de vencimiento y el último resultado; `cancel_routine` la borra.

- El trabajo vencido entra en la cola ordinaria con tu autoridad. Nunca pasa delante de una orden del propietario, y un turno de tiempo libre en marcha se detiene en su límite seguro — salvo un reflejo de seguridad (supervivencia, refugio, hambre), que se deja intacto.
- Una ventana perdida mientras el servidor estaba apagado se salta y nunca se repite, para que una ausencia larga no acumule atrasos. Un salto de `/time` solo mueve el siguiente tick vencido hacia adelante. Cada ocurrencia avanza el horario exactamente una vez, así que una mañana terminada deja la mañana de mañana pendiente — nunca se salta.
- La rutina y su último resultado se guardan en `<world>/friendai/routines/`. Un fallo entre encolar el plan y guardar la rutina se repara en el siguiente inicio: el plan encolado se encuentra de nuevo, su resultado se registra una vez, y la ejecución cuenta para el límite. Solo un plan realmente desaparecido se informa como `interrupted`, y nunca se repite.
- Poner la iniciativa en `passive` o desactivar el tiempo libre detiene nuevos despachos; el trabajo ya encolado puede terminar. `list_routines` y la fila **Routine** del menú muestran la próxima hora de vencimiento y el último resultado.

## Viaje por portal

`travel_through_portal` lleva al compañero a través de un portal del Nether encendido. Si no hay un portal encendido a 16 bloques y el destino es el Overworld o el Nether, primero construye y enciende un marco de obsidiana 4×5 con materiales llevados, y luego entra. El viaje nunca teletransporta al compañero: al entrar en el bloque de portal deja que el juego base aplique sus propias reglas de dimensión y búsqueda de aterrizaje. Antes de partir, el portal de origen se guarda como el lugar `return portal` (tipo `portal`); un lugar que nombraste tú nunca se sobrescribe, un ancla eliminada o renombrada no se recrea en silencio, y el viaje cae al portal más cercano. El End no se puede construir mediante un portal del Nether y es un rechazo tipado.

## Comercio

El propietario puede pedir al compañero que encuentre aldeanos cargados, comerciantes errantes y piglins adultos, que inspeccione las ofertas exactas del juego base, consulte precios recordados y previsualice límites de gasto explícitos. Las notas de mercado se guardan por propietario en `<world>/friendai/trading/`; las cotizaciones y las ubicaciones caducan de forma independiente, y cada compra vuelve a comprobar la oferta real del comerciante. Los pedidos usan la reputación y el inventario propios del compañero y nunca reabastecen el stock ni cambian profesiones por la fuerza.

Los pedidos a comerciantes requieren límites y reservas por objeto. Los reintentos en cola comparten el alcance del turno original del propietario y no pueden aumentar sus límites; las compras pendientes no se repiten tras un reinicio. `obtain_item` solo considera a un comerciante cuando ese mismo turno del propietario ya indicó un presupuesto comercial explícito y una huella de pago. Solo planifica resultados neutros en componentes; los intercambios con componentes exactos usan `trade_item`.

La herramienta `barter` usa un piglin adulto real y la interacción con oro del juego base. Sus resultados son aleatorios, así que el compañero solo informa de los drops atribuidos a ese intento y se detiene en lugar de pagar otra vez si un lingote aceptado no tiene resultado observado. De forma predeterminada usa como máximo ocho lingotes de oro por pedido. Los controles de comercio son privados del propietario en la pestaña Comerciantes. Los valores predeterminados del servidor están en `tasks.trading` de `config/friendai-server.json`; `enabled` puede desactivar todas las herramientas de comercio y las acciones de la interfaz.

## Recuperación de memoria

La recuperación de memoria es un ajuste opcional, desactivado por defecto, en `memory.retrieval` de `config/friendai-server.json`. `lexical` selecciona los hechos que comparten palabras con tu mensaje, filtrados por visibilidad del llamante y redactados antes de puntuar, dentro de `retrievalTopK` y `retrievalMaxChars`; es una coincidencia de palabras, no un modelo semántico, y se ejecuta por completo en el servidor sin proveedor ni descargas. Un índice derivado ausente o desactualizado se reconstruye desde el archivo de memoria del propietario; olvidar o sustituir un hecho lo vuelve irrecuperable de inmediato, y el bloque de memoria acotado ordinario sigue siendo el respaldo.

## Idiomas

La interfaz está disponible en inglés, ruso, alemán (`de_de`), francés (`fr_fr`), español (`es_es`), portugués de Brasil (`pt_br`), chino simplificado (`zh_cn`) y ucraniano (`uk_ua`). El compañero responde en el idioma en el que escribes, o en un idioma fijo si lo estableces. Las voces locales de Piper solo existen para ruso e inglés; una interfaz traducida no añade una voz local, así que para otros idiomas sigue siendo necesaria la síntesis en la nube o el habla en inglés o ruso. Para añadir un idioma, consulta [CONTRIBUTING.md](CONTRIBUTING.md).

| Idioma | Código | Interfaz | Voz local |
|---|---|---|---|
| Inglés | `en_us` | sí | sí |
| Ruso | `ru_ru` | sí | sí |
| Alemán | `de_de` | sí | no |
| Francés | `fr_fr` | sí | no |
| Español | `es_es` | sí | no |
| Portugués brasileño | `pt_br` | sí | no |
| Chino simplificado | `zh_cn` | sí | no |
| Ucraniano | `uk_ua` | sí | no |

## Descarga y versiones

Las versiones se publican en la [página de Releases](https://github.com/NemoKing1210/Friendai/releases). Cada una incluye
exactamente un jar del mod, `friendai-<version>.jar`, y `friendai-<version>.jar.sha256`; descarga ambos, comprueba la suma
de verificación (`sha256sum -c friendai-<version>.jar.sha256`, o `shasum -a 256 -c` en macOS) y coloca el jar en `mods/`
tanto en el cliente como en el servidor. Las notas de la versión son la sección correspondiente de `CHANGELOG.md`.

Cuando `mod_version` cambia en `main`, un `CI gate` en verde inicia el flujo de publicación. Toma el jar verificado de esa
ejecución de CI, etiqueta el commit probado con `vX.Y.Z` y publica la versión con las notas correspondientes.
Consulta `CONTRIBUTING.md` para el ensayo y las comprobaciones locales.

## Contribuir

Lee [CONTRIBUTING.md](CONTRIBUTING.md) para las reglas de ramas, commits, pruebas y traducción.

## Compilación

```bash
./gradlew build        # compile, unit tests and in-game tests
./gradlew test         # unit tests only
./gradlew runGameTest  # Fabric GameTests only
./gradlew runClient    # start a development client
```

## Licencia

[MIT](LICENSE)
