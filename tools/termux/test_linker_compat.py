"""Exercise real spawn file actions, attributes, loader restoration and argv.

Linux uses its own ELF interpreter as a stand-in for the Android linker.
The phone regression additionally exercises the actual Termux CLI/code-mode.
"""
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest


@unittest.skipUnless(sys.platform == 'linux' and shutil.which('gcc'), 'Linux C compiler required')
class LinkerCompatibilityTest(unittest.TestCase):
    def test_spawn_preserves_stdio_cwd_process_group_exit_and_literal_arguments(self):
        with tempfile.TemporaryDirectory(prefix='codex-linker-') as directory:
            root = Path(directory)
            prefix = root/'prefix'
            (prefix/'bin').mkdir(parents=True)
            work = root/'中文 空格'; work.mkdir()
            loader = next(p.resolve() for p in (Path('/lib64/ld-linux-x86-64.so.2'), Path('/lib/ld-linux-aarch64.so.1')) if p.exists())
            library = root/'compat.so'
            subprocess.run(['gcc','-shared','-fPIC','-Wall','-Wextra','-Werror',
                            '-DCODEX_SYSTEM_LINKER="'+str(loader)+'"',str(Path(__file__).with_name('linker_compat.c')),
                            '-ldl','-o',str(library)],check=True)
            source = root/'fixture.c'
            source.write_text(r'''
#define _GNU_SOURCE
#include <spawn.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/wait.h>
#include <unistd.h>
extern char **environ;
int main(int argc, char **argv) {
 if (argc > 1 && !strcmp(argv[1], "child")) {
  char value[4096]; ssize_t n = readlink("/proc/self/exe", value, sizeof(value)-1); if(n<0)return 90; value[n]=0;
  printf("SELF=%s\nARGV0=%s\nARG=%s\nGROUP=%d\nPID=%ld\n",value,argv[0],argv[2],getpgrp()==getpid(),(long)getpid());
  if(!getcwd(value,sizeof(value)))return 91;
  printf("CWD=%s\n",value); return 7;
 }
 if (argc > 1 && !strncmp(argv[1], "exec", 4)) {
  char *args[]={argv[2],"child","中文; $(never run)",NULL};
  char *env[]={"PATH=/usr/bin:/bin",NULL};
  if(chdir(argv[3]))return 95;
  clearenv();setenv("PATH","/usr/bin:/bin",1);
  if(!strcmp(argv[1],"execvp"))execvp(argv[2],args);
  else if(!strcmp(argv[1],"execvpe"))execvpe(argv[2],args,env);
  else if(!strcmp(argv[1],"execv"))execv(argv[2],args);
  else execve(argv[2],args,env);
  perror("exec after clearenv");return 96;
 }
 posix_spawn_file_actions_t actions; posix_spawn_file_actions_init(&actions);
 posix_spawn_file_actions_addchdir_np(&actions,argv[2]);
 posix_spawnattr_t attributes; posix_spawnattr_init(&attributes);
 posix_spawnattr_setflags(&attributes,POSIX_SPAWN_SETPGROUP);posix_spawnattr_setpgroup(&attributes,0);
 char *args[]={argv[1],"child","中文; $(never run)",NULL};
 char *env[]={"PATH=/usr/bin:/bin",NULL};
 pid_t child;int result=argc>3 && !strcmp(argv[3],"spawnp")
  ? posix_spawnp(&child,argv[1],&actions,&attributes,args,env)
  : posix_spawn(&child,argv[1],&actions,&attributes,args,env);
 posix_spawn_file_actions_destroy(&actions);posix_spawnattr_destroy(&attributes);
 if(result){fprintf(stderr,"SPAWN=%d\n",result);return 92;}
 int status;if(waitpid(child,&status,0)<0)return 93;return WIFEXITED(status)?WEXITSTATUS(status):94;
}
''')
            fixture = root/'fixture'
            subprocess.run(['gcc','-Wall','-Wextra',str(source),'-o',str(fixture)],check=True)
            child = prefix/'bin/child'
            shutil.copyfile(fixture,child); child.chmod(0o755)
            alias = prefix/'bin/中文 alias'
            alias.symlink_to('child')
            interpreter_alias = prefix/'bin/interpreter-alias'
            interpreter_alias.symlink_to('child')
            env={**os.environ,'LD_PRELOAD':str(library),'CODEX_TERMUX_PRELOAD':str(library),
                 'CODEX_TERMUX_PREFIX':str(prefix)}
            for program in (child, alias, prefix/'bin/script'):
                if program.name=='script':
                    program.write_text('#!'+str(child)+' child\n');program.chmod(0o755)
                result=subprocess.run([str(fixture),str(program),str(work)],env=env,capture_output=True,text=True,timeout=10)
                self.assertEqual(7,result.returncode,result.stderr)
                self.assertIn('GROUP=1',result.stdout)
                self.assertIn('CWD='+str(work),result.stdout)
                self.assertIn('SELF='+str(child),result.stdout)
                self.assertIn('ARGV0='+str(child if program.name=='script' else program),result.stdout)
                if program==child:self.assertIn('ARG=中文; $(never run)',result.stdout)
            script_alias = prefix/'bin/script-alias'
            script_alias.write_text('#!'+str(interpreter_alias)+' child\n');script_alias.chmod(0o755)
            result=subprocess.run([str(fixture),str(script_alias),str(work)],env=env,capture_output=True,text=True,timeout=10)
            self.assertEqual(7,result.returncode,result.stderr)
            self.assertIn('ARGV0='+str(interpreter_alias),result.stdout)
            self.assertIn('SELF='+str(child),result.stdout)
            for program in (interpreter_alias, alias):
                search_env={**env,'PATH':str(prefix/'bin')+':'+os.environ.get('PATH','')}
                result=subprocess.run([str(fixture),program.name,str(work),'spawnp'],env=search_env,capture_output=True,text=True,timeout=10)
                self.assertEqual(7,result.returncode,result.stderr)
                self.assertIn('ARGV0='+str(program),result.stdout)
                self.assertIn('SELF='+str(child),result.stdout)
            for method in ('execve','execv','execvp','execvpe'):
                for program in (child, alias):
                    with self.subTest(method=method, program=program.name):
                        with subprocess.Popen([str(fixture),method,str(program),str(work)],env=env,stdout=subprocess.PIPE,stderr=subprocess.PIPE,text=True) as process:
                            output, errors = process.communicate(timeout=10)
                            self.assertEqual(7,process.returncode,errors)
                            self.assertIn('PID='+str(process.pid),output)
                            self.assertIn('SELF='+str(child),output)
                            self.assertIn('ARGV0='+str(program),output)
                            self.assertIn('ARG=中文; $(never run)',output)
                            self.assertIn('CWD='+str(work),output)


if __name__ == '__main__': unittest.main()
