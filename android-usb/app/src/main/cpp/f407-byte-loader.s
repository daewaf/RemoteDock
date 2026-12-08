.syntax unified
.thumb
.cpu cortex-m4
loop:
 ldrb r4,[r0],#1
 strb r4,[r1],#1
 dsb
wait_busy:
 ldr r4,[r3]
 tst r4,#0x10000
 bne wait_busy
 tst r4,#0xf2
 bne done
 subs r2,#1
 bne loop
done:
 bkpt #0
 b done
