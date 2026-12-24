# Prueba opcional de restauración SAF

La clase `LibrarySafTest` se omite si falta el argumento `safFixture=true`. Instala SnapSeal QA y el APK de instrumentación de la misma compilación de depuración. El test se ejecuta únicamente en el paquete aislado. Desde PowerShell, elige el dispositivo autorizado y comprueba el destino antes de iniciar la prueba.

```powershell
$serial = Read-Host 'Identificador del dispositivo'
$pkg = 'org.snapseal.nativeapp.qa'
$runner = "$pkg.test/androidx.test.runner.AndroidJUnitRunner"
$target = @(adb -s $serial shell pm list instrumentation $pkg)
if ($LASTEXITCODE -ne 0 -or "instrumentation:$runner (target=$pkg)" -notin $target) {
    throw 'Falta la pareja de APK de SnapSeal QA.'
}
adb -s $serial shell am instrument -w -r -e safFixture true -e class org.snapseal.nativeapp.LibrarySafTest $runner
```

El resultado esperado es `OK (1 test)`. No hace falta elegir una carpeta ni conceder acceso a archivos personales.

1. El APK de pruebas crea un directorio UUID en su caché y concede a SnapSeal permisos de árbol revocables.
2. SnapSeal persiste la concesión real, guarda un WAV sintético y crea otro documento con el mismo nombre y contenido distinto.
3. Se mueve el WAV a la Papelera. La prueba fuerza una lectura truncada, comprueba que desapareció únicamente el archivo incompleto y restaura el WAV con un identificador nuevo.
4. Se repite la restauración desde la Bóveda, con clave aislada. Se comparan los bytes y se verifica que el documento homónimo sigue intacto.
5. La prueba libera el permiso persistente, revoca la concesión temporal y retira sus directorios y su alias de prueba.

El proveedor y la actividad de resultado se declaran solo en `src/androidTest/AndroidManifest.xml`. El [proveedor de documentos](https://developer.android.com/guide/topics/providers/create-document-provider) exige `MANAGE_DOCUMENTS` y no anuncia raíces al selector. La actividad de resultado requiere el permiso de firma que AndroidX ya declara en la aplicación. Únicamente puede [conceder o revocar acceso](https://developer.android.com/reference/android/content/Context#grantUriPermission(java.lang.String,%20android.net.Uri,%20int)) a un árbol de UUID del propio proveedor y al paquete de SnapSeal. El proveedor ignora nombres de entrada al construir rutas y entrega identificadores propios.

La prueba ejercita las funciones de publicación, Papelera y Bóveda sin escribir en la cola o en las preferencias del usuario. No reproduce la elección manual de una carpeta ni las particularidades de un proveedor externo.
