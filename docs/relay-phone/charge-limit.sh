#!/system/bin/sh
# PC Relay phone: keep the battery between 70 and 80 % while it lives on the charger.
B=/sys/class/power_supply/battery
until [ "$(getprop sys.boot_completed)" = 1 ]; do sleep 5; done
while true; do
  c=$(cat $B/capacity)
  if [ "$c" -ge 80 ]; then echo 1 > $B/input_suspend
  elif [ "$c" -le 70 ]; then echo 0 > $B/input_suspend
  fi
  sleep 60
done
