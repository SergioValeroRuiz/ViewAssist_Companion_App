# Versión de casa de View Assist Companion

Fork de [msp1974/ViewAssist_Companion_App](https://github.com/msp1974/ViewAssist_Companion_App) (licencia Apache 2.0) con unos pocos cambios nuestros.

## Qué cambia

- **Errores de «Hola casita»:** manda al Home Assistant de casa los audios en los que la palabra salta sola o no se oye. Apagado hasta que Home Assistant le da la dirección.
- **Sin Firebase** (estadísticas y avisos de fallos) y sin el aviso de versión nueva de GitHub.
- **Pixel 4a (5G) y POCO X3 Pro:** ya saben su ID. La app puede vibrar.
- **Te oye con música:** quita del micro la música de Music Assistant y la voz de la casa que suenan por el propio móvil. Interruptor «Echo cancellation» (ajustes de la app, Experimental), encendido de serie. No quita los vídeos de la pantalla.
- **Te oye con la tele puesta,** si hay junto a ella una caja que escucha su salida óptica (una Raspberry Pi con `tv-sound`, de `home-nas`). La app la busca sola por la red; sin ella no cambia nada. Mientras la tele suena, el micro va 160 ms por detrás, para esperar a su sonido. Interruptor «Remove the TV too», encendido de serie. Código en `TvSound.kt` (relojes) y `TvSoundReceiver.kt` (red). En el registro sale cada 10 s «TV: removing N dB»; con una grabación del salón, hecha con otro móvil, quitó de 14 a 17 dB.
- **Interruptor «Fixed screen»** (ajustes de la app, General). Apagado, que es como viene, la app es una más: no se ofrece como pantalla de inicio, no sale con el móvil bloqueado, no toca brillo, alarmas, notificaciones ni wifi, no se vuelve a abrir sola y «Close App», en su aviso, la cierra. Encendido, el móvil se queda como pantalla fija. Se cambia cuando se quiera, sin reinstalar.
- **La música vuelve a su volumen** acabe como acabe el turno: cancelado, sin entender o sin respuesta. En la 0.14.2 original se quedaba baja hasta que la casa hablaba; el autor lo tiene arreglado para la siguiente. Prueba en `.github/android-test`.
- **Se conecta a su altavoz Bluetooth:** cuando Home Assistant enciende el altavoz de la habitación se lo dice a la app, que se conecta a él y pone por ahí el sonido. Tiene que estar ya emparejado con el móvil. Usa la misma función que los ajustes de Android, que no es pública: comprobado en el código de Android 13; en otra versión podría dejar de ir. Código en `BluetoothSpeaker.kt`.
- **Por el altavoz Bluetooth solo va la música.** La voz de Casita, sus sonidos y las alarmas salen siempre por el móvil: el altavoz puede estar apagado o puesto en el móvil de otra persona, y entonces no se oirían (`AudioOutputRouter.resolveVoiceDevice`).
- **En silencio, la música no baja cuando contesta o avisa:** solo mientras escucha. La respuesta se lee en la pantalla.
- **La música no se corta por Bluetooth:** las horas que da Android de lo que suena por un altavoz Bluetooth bailan unos milisegundos, y el reproductor de Music Assistant lo tomaba por una pérdida de sincronía y cortaba cada pocos segundos. `PresentationClock.kt` las alisa. En el registro (`get-logs`) sale cada 10 s «Bluetooth timestamps swing N ms, N underruns»; no debería salir «Lost sync» más que al empezar.
- **Se actualiza por wifi:** Home Assistant (integración `wake_review` de `home-nas`) avisa de cada versión nueva y, cuando se le dice, la app se la descarga de él, comprueba el archivo y se instala sola. Hace falta Android 12 o más y, una vez, el permiso «Instalar aplicaciones desconocidas» (ajustes de la app, General, «Update without asking»); si no, hay que aceptarla en la pantalla. Android solo admite un APK con nuestra firma. Lo de la app original para actualizarse está apagado: ofrecería la suya. Código en `AppUpdate.kt`; la prueba, en un Android de verdad, en `.github/android-test`.
- **Vuelve a abrirse tras actualizarse** si tiene el permiso «Mostrar sobre otras apps» (ajustes de la app, General, «Reopen after updating»). Ser la pantalla de inicio no basta. Si no lo tiene, deja un aviso para abrirla.
- **Dice la temperatura de la batería** a Home Assistant (dato `battery_temperature`, cada medio grado o cada 10 minutos). La integración de VACA no la enseña: el sensor lo pone `wake_review`, de `home-nas`, que avisa si se calienta. Prueba en `.github/android-test`.
- **La versión lleva el número de compilación** (`0.14.2+casita.100091`): así sabe Home Assistant cuál tiene cada pantalla.

## Ramas

- `dev`: copia del original. No se toca.
- `casita/<versión>`: el original en esa versión, con nuestros commits encima. Base de la 0.14.2: `51ae82d` (la etiqueta `v0.14.2` no trae el código Android).

## Pasar a una versión nueva

1. Actualizar `dev` y crear `casita/<nueva>` desde el commit de esa versión.
2. `git cherry-pick 51ae82d..casita/0.14.2` y resolver los choques. La rama anterior no se toca.
3. `versionName` tiene que acabar en `+casita`: Home Assistant lo busca.
4. Al subir la rama, GitHub la compila. Probarla en un móvil, con la integración de Home Assistant en la misma versión.
5. Si no convence, volver a compilar la rama anterior: lleva un número más alto y se instala encima.

## Firma

El APK solo sale si están los secretos `KEYSTORE_FILE` (el `.jks` en base64) y `KEYSTORE_PASSWORD`. Sin ellos, GitHub solo comprueba que compila.
