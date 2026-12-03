# Tunel

App Android de tunel VPN con inyeccion de latencia, jitter y perdida de paquetes.

## Compilar el APK

1. Crea un repositorio nuevo en GitHub y sube todos estos archivos.
2. Entra en la pestana **Actions** y espera a que termine el workflow `build`.
3. Abre la ejecucion terminada y descarga el artifact `tunel-debug`.
4. Descomprime el zip y tendras `app-debug.apk`.

## Relay

El tunel necesita un servidor UDP que haga el reenvio. En un VPS Linux:

    sudo apt install -y python3
    sudo python3 relay/server.py

Abre el puerto UDP elegido en el firewall y pon en la app la IP del VPS y ese puerto.

## Uso

1. Rellena host y puerto del relay y pulsa Guardar.
2. Elige modo, latencia, jitter y perdida.
3. Enciende el interruptor y acepta el permiso de VPN.
4. Con la burbuja activa puedes encender y apagar desde encima de cualquier app.

Para no enrutar todo, cambia la lista de rutas por los rangos CIDR concretos.
