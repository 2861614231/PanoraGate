package com.panora.gate.fortress.ssh;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.function.Predicate;

final class SshShadowInput {
    private final OutputStream target;
    private final SshCommandAuditor auditor;
    private final Predicate<String> submit;
    private final StringBuilder line=new StringBuilder();
    private final StringBuilder escape=new StringBuilder();
    private int cursor;
    private boolean unknown;
    private boolean previousCr;

    SshShadowInput(OutputStream target,SshCommandAuditor auditor,Predicate<String> submit) {
        this.target=target; this.auditor=auditor; this.submit=submit;
    }

    void accept(byte[] input) throws IOException {
        boolean pendingInputChecked=false;
        boolean pendingInputAllowed=false;
        for(byte value:input) {
            int key=value & 0xff;
            boolean delimiter=key=='\r' || key=='\n' || key==15;
            if(key=='\n' && previousCr) { previousCr=false; continue; }
            previousCr=key=='\r';
            if(auditor.isInteractiveMode()) {
                reset();
                write(key);
                auditor.submitInput(Character.toString(key));
                continue;
            }
            if(auditor.isAwaitingBashPrompt()) {
                if(key==3 || delimiter) {
                    if(key==3 || submit.test(null)) write(key);
                    reset();
                } else {
                    unknown=true;
                    if(!pendingInputChecked) {
                        pendingInputAllowed=!auditor.checkCommandLine(null).denied;
                        pendingInputChecked=true;
                    }
                    if(pendingInputAllowed) write(key);
                }
                continue;
            }
            pendingInputChecked=false;
            if(delimiter) {
                String command=unknown || !escape.isEmpty()?null:decode();
                if(!submit.test(command)) {
                    write(0x05);
                    write(0x15);
                    reset();
                    continue;
                }
                if(command==null) auditor.expectBashPrompt();
                else if(!command.isBlank()) auditor.noteExpectReport();
                reset();
            } else if(!escape.isEmpty() || key==27) {
                editEscape(key);
            } else {
                switch(key) {
                    case 3 -> reset();
                    case 8,127 -> { if(cursor>0) deletePrevious(); }
                    case 1 -> cursor=0;
                    case 5 -> cursor=line.length();
                    case 11 -> line.setLength(cursor);
                    case 21 -> { line.delete(0,cursor); cursor=0; }
                    default -> {
                        if(key>=32 && line.length()<16384) line.insert(cursor++,(char)key);
                        else unknown=true;
                    }
                }
            }
            write(key);
        }
    }

    private String decode() {
        byte[] bytes=line.toString().getBytes(StandardCharsets.ISO_8859_1);
        String command=new String(bytes,StandardCharsets.UTF_8);
        return command.indexOf('\ufffd')>=0?null:command.trim();
    }

    private void editEscape(int key) {
        escape.append((char)key);
        if(escape.length()==1) return;
        String sequence=escape.toString();
        boolean csi=sequence.startsWith("\033[") || sequence.startsWith("\033O");
        if(csi && (escape.length()==2 || (key<0x40 || key>0x7e) && escape.length()<8)) return;
        switch(sequence) {
            case "\033[D", "\033OD" -> { if(cursor>0) cursor=previous(cursor); }
            case "\033[C", "\033OC" -> { if(cursor<line.length()) cursor=next(cursor); }
            case "\033[H", "\033OH" -> cursor=0;
            case "\033[F", "\033OF" -> cursor=line.length();
            case "\033[3~" -> { if(cursor<line.length()) line.delete(cursor,next(cursor)); }
            default -> unknown=true;
        }
        escape.setLength(0);
    }

    private void deletePrevious() {
        int start=previous(cursor);
        line.delete(start,cursor); cursor=start;
    }

    private int previous(int index) {
        do { index--; } while(index>0 && (line.charAt(index)&0xc0)==0x80);
        return index;
    }

    private int next(int index) {
        do { index++; } while(index<line.length() && (line.charAt(index)&0xc0)==0x80);
        return index;
    }

    private void reset() {
        line.setLength(0); escape.setLength(0); cursor=0; unknown=false;
    }

    private void write(int key) throws IOException {
        auditor.observeForwardedInput((char)key);
        synchronized(target) { target.write(key); target.flush(); }
    }
}
