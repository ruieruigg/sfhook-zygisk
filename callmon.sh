#!/system/bin/sh
TRIGGER="/data/user/0/com.sgs.next/files/sfhook_trigger"
REC="/data/user/0/com.sgs.next/files/sfhook_recording"
DISABLED=0
while true; do
  if [ -f "$TRIGGER" ]; then
    rm -f "$TRIGGER"
    /system/bin/am start-foreground-service -n com.sgs.next/.pd.service.record.RecordingCallService >/dev/null 2>&1
  fi
  if [ -f "$REC" ]; then
    if [ "$DISABLED" = "0" ]; then
      appops set --uid 10131 RECORD_AUDIO ignore >/dev/null 2>&1
      appops set --uid 10131 PHONE_CALL_MICROPHONE ignore >/dev/null 2>&1
      /system/bin/am stopservice -n com.android.incallui/.recorder.CallRecorderService >/dev/null 2>&1
      DISABLED=1
    fi
  else
    if [ "$DISABLED" = "1" ]; then
      appops set --uid 10131 RECORD_AUDIO allow >/dev/null 2>&1
      appops set --uid 10131 PHONE_CALL_MICROPHONE allow >/dev/null 2>&1
      DISABLED=0
    fi
  fi
  sleep 0.5
done
