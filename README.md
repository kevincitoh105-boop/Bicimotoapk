# Voice Studio Mobile · conversión de voz local

Este ramal prepara una descarga Android de **Voice Studio Mobile 0.4.3**, una aplicación comunitaria de conversión RVC. La inferencia se ejecuta en el teléfono: el audio no necesita enviarse a un servidor para convertirse.

> **Importante:** no es Applio completo ni entrena una voz nueva en Android. Convierte audio con un modelo RVC ya preparado. La aplicación no incluye modelos de voz personales; para crear/exportar un modelo propio, el proyecto upstream requiere su conversor para Windows. Sin un modelo RVC compatible, instalar la APK por sí solo no permite clonar una voz.

## APK

La acción de GitHub descarga la versión oficial publicada por el autor, comprueba su SHA-256 y verifica la firma Android. No vuelve a firmar el APK ni genera una clave temporal.

- [Descargar desde Releases](https://github.com/kevincitoh105-boop/Bicimotoapk/releases/tag/voice-studio-mobile-latest)
- [Release oficial del autor](https://github.com/ys05086/rvc-voice-studio-mobile/releases/tag/v0.4.3)
- [Código fuente original](https://github.com/ys05086/rvc-voice-studio-mobile/tree/v0.4.3)

## Compatibilidad conocida

- Android 10 o posterior.
- Teléfono ARM64.
- La conversión por archivo y el modo en vivo pueden usar CPU/GPU; la ruta NPU optimizada está probada principalmente en un Snapdragon 8 Gen 2. En otros chips se puede usar CPU/GPU, con rendimiento no garantizado.
- Los modelos comunes se descargan desde los ajustes de la aplicación (aprox. 1,1 GB). El modelo de voz personal debe prepararse aparte.

## Firma y actualizaciones

Se distribuye el APK original de Voice Studio 0.4.3, con su firma original. El autor indica que la versión usa el mismo certificado de firma que sus versiones anteriores. El workflow comprueba el SHA-256 exacto y la validez de la firma; **si no coincide, la publicación falla**. No se sustituye esa identidad por una clave aleatoria de GitHub Actions.

Las futuras actualizaciones deben proceder de la misma línea oficial y conservar el certificado. No se debe cambiar el paquete ni volver a firmar el APK con otra clave.

## Licencia y atribución

La aplicación original está publicada bajo MIT. Se conservan su aviso de licencia y el aviso de componentes de terceros en este repositorio. Consulta `LICENSE-VoiceStudio-MIT` y `NOTICE-VoiceStudio.md`.

Proyecto original: https://github.com/ys05086/rvc-voice-studio-mobile
