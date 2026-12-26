# Versión de casa de View Assist Companion

Fork de [msp1974/ViewAssist_Companion_App](https://github.com/msp1974/ViewAssist_Companion_App) (licencia Apache 2.0) con unos pocos cambios nuestros.

## Qué cambia

- **Errores de «Hola casita»:** manda al Home Assistant de casa los audios en los que la palabra salta sola o no se oye. Apagado hasta que Home Assistant le da la dirección.
- **Sin Firebase** (estadísticas y avisos de fallos) y sin el aviso de versión nueva de GitHub.
- **Pixel 4a (5G):** ya sabe su ID y puede vibrar.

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

## Versión de prueba para un móvil de uso diario

`./gradlew :app:assembleGuest` (necesita `google-services.json` también con el paquete `com.msp1974.vacompanion.guest`) hace «Casita (prueba)», que se instala al lado de la normal. Es la misma app, pero no puede ser la pantalla de inicio, no sale con el móvil bloqueado, no toca brillo, alarmas ni notificaciones, y no se vuelve a abrir sola. Atrás la manda al fondo y «Close App», en su aviso, la cierra. Para dejar el móvil como pantalla fija, se desinstala y se pone la normal.
