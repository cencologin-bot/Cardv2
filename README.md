# Card Detector Android — 0.5.0

App Android nativa (Kotlin + OpenCV + MediaProjection) que reconoce **rango y palo** de cartas en una región de la
pantalla que tú autorizas y eliges. Todo el procesamiento es local.

## Qué cambió respecto a 0.2.0 (resultado de la revisión completa)

**Reconocimiento (cambio más importante)**
- Se comprobó con simulación (`tools/reference_matcher.py`) que el comparador anterior solo funcionaba si el parche medía
  ~75–130 px de ancho en pantalla (0/13 aciertos con 30–60 px) y que comparar el parche completo confunde cartas
  parecidas (6/8 y Qs/Qc: correlación cruzada 0.95–0.97).
- Ahora: **etapa 1** rango (13 plantillas), **etapa 2** palo (4 plantillas) bajo el rango; 12 escalas, supresión de
  duplicados, varias cartas por región, resultado ordenado de izquierda a derecha.
- Plantillas precalculadas una vez (antes se redimensionaban 156 veces por fotograma). Bloqueo de escala tras detectar
  (~2.7× más rápido), barrido completo cada 10 fotogramas.
- Resultados de simulación (escenas sintéticas, 252 cartas): 251/252 aciertos, 0 falsos positivos y 0/40 falsos
  positivos en fotogramas sin cartas; con ruido alto (σ=12) y desenfoque: 243/252.

**Estabilidad**
- Cierre nativo: `onDestroy` liberaba los `Mat` mientras el hilo de trabajo aún los usaba → ahora todo se libera en ese hilo.
- Limitador de FPS que **descartaba** el último fotograma: si la pantalla quedaba quieta, el resultado final nunca se
  calculaba → ahora el último fotograma se retiene y se procesa.
- `START_STICKY` en cambio de región dejaba un servicio en primer plano sin captura → eliminado.
- Tamaño de captura con `WindowMetrics` (antes excluía barras de sistema en algunos equipos), límite de 2048 px y
  adaptación a rotación/plegado (`VirtualDisplay.resize`).
- Copia solo de las filas del ROI respetando `rowStride` (antes: pantalla completa → 3 bitmaps por fotograma).
- Estado compartido con `StateFlow` en lugar de `BroadcastReceiver`: sobrevive a rotación y a segundo plano. Antes, al
  girar el móvil la app olvidaba que la captura seguía activa y perdía la región.
- ROI validado (NaN, tamaños, límites); persistido en preferencias.
- Si OpenCV, las plantillas o MediaProjection fallan, la interfaz lo muestra (antes el servicio se cerraba en silencio).
- **Capa flotante** con resultados en tiempo real sobre otras apps; la notificación obligatoria queda mínima y estática, con botón **Detener**.

**Interfaz**: dimensiones en dp/sp (antes px), bordes de sistema en Android 15+ (edge-to-edge), selector con la
proporción real de la pantalla, 4 esquinas redimensionables, no bloquea el scroll, textos en `strings.xml`, icono.

**Proyecto**: `versionName` coherente, CI con pruebas unitarias, `.gitignore`.

## Capturador de mano y capturador de mesa (0.5.0)
La app tiene ahora dos capturadores independientes, cada uno con su región, su marco de color sobre la pantalla y su
propio seguimiento:
- **MANO** (verde): hasta **2** cartas.
- **MESA** (azul): hasta **5** cartas.
Ambos se analizan en cada fotograma con el mismo reconocedor de rango + palo. Si una región detecta más cartas de las
que admite, se conservan las más fiables (ordenadas de izquierda a derecha). El panel flotante muestra las dos secciones
(`MANO · 2/2`, `MESA · 3/5`) con su región y el tiempo de análisis de cada una; 🔓/🔒 fija los dos marcos a la vez.
La región de la mano conserva la que ya tenías guardada; la de la mesa empieza en la zona central de la pantalla.

## Respuesta en tiempo real (0.4.0)
Antes cada fotograma repetía la búsqueda completa (≈340 ms en el equipo de pruebas). Ahora:
- **Seguimiento:** las cartas encontradas se verifican en una ventana diminuta cada fotograma; la búsqueda completa solo
  se repite si una carta desaparece o cambia, si cambia algo fuera de las cartas, o cada 12 fotogramas.
- **Fotograma idéntico → resultado inmediato**, sin análisis.
- Ritmo de análisis de ~5 a ~16 FPS (intervalo mínimo 60 ms).
- Simulación (`python3 tools/tracking_benchmark.py`): 12 ms/fotograma de media (41 ms con una animación ajena en
  pantalla) frente a ≈340 ms, 0 fotogramas de retraso al aparecer/cambiar/desaparecer una carta y 144/144 aciertos
  estables; la precisión de reconocimiento no cambia (251/252). Tiempos medidos en un PC: en el móvil serán mayores.

## Versiones (verificadas en noviembre de 2026)
Android Gradle Plugin 9.5.0 (Kotlin integrado) · Gradle 9.6.0 · JDK 17 · compileSdk 37 / targetSdk 36 / minSdk 26 ·
OpenCV 4.14.0 · AndroidX core 1.19.1, appcompat 1.8.0, lifecycle 2.11.0 · Material 1.13.0.
OpenCV 5.x existe, pero cambia APIs (guía de migración 4→5); se mantiene 4.14 por estabilidad.

## Compilar
**GitHub Actions**: sube la carpeta a un repositorio → pestaña *Actions* → *Android CI* → artifact `CardDetector-debug-apk`.

**Local**: `gradle wrapper` (una vez, genera `gradlew`) y luego `./gradlew :app:assembleDebug`.
APK: `app/build/outputs/apk/debug/app-debug.apk`.

## Uso
1. Abre la app y coloca el rectángulo sobre la zona donde aparecen **rango y palo** (opcional: también se puede hacer
   después, directamente sobre la otra app).
2. **Iniciar captura** y acepta los permisos de Android (la primera vez: *Mostrar sobre otras apps*).
3. La app pasa a segundo plano y aparecen dos capas sobre la otra app:
   - **Marco verde de la región**, visible todo el tiempo. Arrastra el interior para moverlo y una esquina para
     redimensionarlo. Cada cambio se aplica al instante: no hay botón de aplicar. Se guarda al soltar.
   - **Panel de estado** en tiempo real: cartas, porcentaje, tiempo de análisis, región actual (arrastrable desde la
     cabecera). 🔓/🔒 fija el marco (los toques pasan a la app de debajo; úsalo mientras juegas) y ✕ detiene la captura.
4. Detener desde ✕, desde la notificación mínima o desde la pantalla de Card Detector.

## Cómo elegir bien la región
- El glifo del rango debe medir aprox. **14–104 px** (en la imagen analizada). Regiones con lado > 720 px se reducen
  automáticamente, así que una región ajustada ahorra CPU y mejora la detección de glifos pequeños.
- Si giras el dispositivo, vuelve a ajustar la región (las coordenadas son relativas a la pantalla).
- Las plantillas usan el diseño de las 52 imágenes incluidas (fuente sans-serif condensada). Otras tipografías pueden
  requerir regenerar plantillas o bajar los umbrales (`RANK_THRESHOLD`, `SUIT_THRESHOLD`).

## Plantillas y calibración
- `assets/cards/` — las 52 cartas originales. `assets/templates/` — 13 rangos + 4 palos derivados
  (`python3 tools/build_templates.py`).
- `tools/reference_matcher.py` — especificación ejecutable del algoritmo (mismos parámetros que `CardMatcher.kt`) con
  escenas sintéticas: `python3 tools/reference_matcher.py`. Mantén ambos sincronizados.

## Límites
- Apps con `FLAG_SECURE` o DRM entregan pantalla negra (la app lo indica).
- **La notificación no se puede eliminar:** Android exige una notificación mientras una app captura la pantalla. Se dejó
  al mínimo (canal de importancia mínima, silenciosa, sin datos); los resultados van en la capa flotante.
- Las capas también aparecen en la captura. El borde y los tiradores del marco se dibujan **fuera** de la región; el
  panel de estado empieza arriba a la izquierda: si lo arrastras dentro de la región, su texto entrará en el análisis.
- Con el marco desbloqueado, los toques dentro de la región no llegan a la app de debajo: bloquéalo (🔒) para jugar.
- Sin el permiso "Mostrar sobre otras apps" la captura funciona, pero no hay capa de resultados.
- Android 15+ muestra un indicador mientras se captura; en Android 14+ el usuario puede elegir "una sola app".
- Bibliotecas nativas de OpenCV: antes de publicar en Google Play verifica la alineación de 16 KB
  (`check_elf_alignment.sh`); para instalar el APK por tu cuenta no aplica.
- El análisis no se repite si la pantalla permanece idéntica tras cambiar la región; llega con el siguiente cambio.
