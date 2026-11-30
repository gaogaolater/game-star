.intel_syntax noprefix
.code16
.global _start
.text
_start:
    mov ax, 3
    int 0x10
    mov dx, offset title
    mov ah, 9
    int 0x21
    mov ax, 0xb800
    mov es, ax
    mov di, 80*12*2+40*2
    mov si, offset stars
place_star:
    lodsw
    test ax, ax
    jz victory
    mov bx, ax
    mov word ptr es:[bx], 0x0e2a
draw:
    mov word ptr es:[di], 0x0b40
    xor ah, ah
    int 0x16
    cmp al, 27
    je quit
    mov dx, di
    cmp ah, 0x48
    jne down
    sub dx, 160
down:
    cmp ah, 0x50
    jne left
    add dx, 160
left:
    cmp ah, 0x4b
    jne right
    sub dx, 2
right:
    cmp ah, 0x4d
    jne check
    add dx, 2
check:
    cmp dx, 320
    jb draw
    cmp dx, 4000
    jae draw
    mov word ptr es:[di], 0x0720
    mov di, dx
    cmp di, bx
    jne draw
    jmp place_star
victory:
    mov dx, offset cleared
    mov ah, 9
    int 0x21
    xor ah, ah
    int 0x16
    jmp _start
quit:
    mov ax, 0x4c00
    int 0x21
title: .ascii "STAR TRAIL   /   Collect the five stars with the arrow keys.\r\n$"
cleared: .ascii "All five found!  Press a key to play again.$"
stars: .word 12*160+45*2, 8*160+45*2, 8*160+35*2, 15*160+35*2, 15*160+42*2, 0
