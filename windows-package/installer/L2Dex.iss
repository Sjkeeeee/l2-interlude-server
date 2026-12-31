#ifndef Payload
#error "Передайте /DPayload=путь-к-распакованному-ZIP"
#endif
#ifndef OutputFolder
#error "Передайте /DOutputFolder=путь-к-артефактам"
#endif

[Setup]
AppId={{8AF15E3B-B865-4B2C-A624-54ED3C8B36D9}
AppName=L2Dex Interlude
AppVersion=1.0
DefaultDirName={sd}\L2Dex
DefaultGroupName=L2Dex
UsePreviousAppDir=no
PrivilegesRequired=lowest
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
MinVersion=10.0
OutputDir={#OutputFolder}
OutputBaseFilename=L2Dex-Setup
Compression=lzma2/normal
SolidCompression=yes
CloseApplications=no
RestartApplications=no
WizardStyle=modern
SetupLogging=yes

[Languages]
Name: "russian"; MessagesFile: "compiler:Languages\Russian.isl"

[Files]
Source: "{#Payload}\*"; DestDir: "{app}"; Excludes: "game\config\Database.ini,login\config\Database.ini"; Flags: recursesubdirs createallsubdirs ignoreversion
Source: "{#Payload}\game\config\Database.ini"; DestDir: "{app}\game\config"; Flags: ignoreversion uninsneveruninstall
Source: "{#Payload}\login\config\Database.ini"; DestDir: "{app}\login\config"; Flags: ignoreversion uninsneveruninstall
Source: "remove-server-data.ps1"; DestDir: "{app}"; Flags: ignoreversion

[Tasks]
Name: "desktop"; Description: "Создать ярлык панели на рабочем столе"; Flags: unchecked

[Icons]
Name: "{group}\Панель управления L2Dex"; Filename: "{app}\control_panel.bat"; WorkingDir: "{app}"
Name: "{group}\Запустить сервер"; Filename: "{app}\start_all.bat"; WorkingDir: "{app}"
Name: "{group}\Остановить сервер"; Filename: "{app}\stop_all.bat"; WorkingDir: "{app}"
Name: "{userdesktop}\Панель управления L2Dex"; Filename: "{app}\control_panel.bat"; WorkingDir: "{app}"; Tasks: desktop

[Code]
var
  Provisioned: Boolean;

function DirectoryIsEmpty(const Directory: String): Boolean;
var
  Found: TFindRec;
begin
  Result := True;
  if FindFirst(AddBackslash(Directory) + '*', Found) then
  try
    repeat
      if (Found.Name <> '.') and (Found.Name <> '..') then begin
        Result := False;
        Exit;
      end;
    until not FindNext(Found);
  finally
    FindClose(Found);
  end;
end;

function PrepareToInstall(var NeedsRestart: Boolean): String;
var
  Root: String;
  Index: Integer;
begin
  Result := '';
  Root := WizardDirValue;
  if Length(Root) <= 3 then begin
    Result := 'Укажите отдельную папку, например C:\L2Dex.';
    Exit;
  end;
  for Index := 1 to Length(Root) do begin
    if not ((Pos(Root[Index], 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_.-\') > 0) or
      ((Index = 2) and (Root[Index] = ':'))) then begin
      Result := 'Укажите папку без пробелов и кириллицы, например C:\L2Dex.';
      Exit;
    end;
  end;
  if not DirectoryIsEmpty(Root) then
    Result := 'Выбранная папка должна быть пустой. Укажите новую папку для L2Dex.';
end;

function RunPowerShell(const Script, Arguments: String; var ExitCode: Integer): Boolean;
begin
  ExitCode := -1;
  Result := ExecAndLogOutput(ExpandConstant('{sys}\WindowsPowerShell\v1.0\powershell.exe'),
    '-NoProfile -NonInteractive -ExecutionPolicy Bypass -File "' +
    ExpandConstant('{app}\' + Script) + '" ' + Arguments,
    ExpandConstant('{app}'), SW_HIDE, ewWaitUntilTerminated, ExitCode, nil) and (ExitCode = 0);
end;

procedure CurStepChanged(Step: TSetupStep);
var
  Code: Integer;
begin
  if Step = ssPostInstall then begin
    if not SaveStringToFile(ExpandConstant('{app}\.l2dex-installer'), 'L2Dex Windows Setup', False) then
      RaiseException('Не удалось записать признак установленного L2Dex.');
    Provisioned := RunPowerShell('install.ps1', '-GenerateDbPassword', Code) and
      FileExists(ExpandConstant('{app}\runtime\db.port')) and DirExists(ExpandConstant('{app}\runtime\data\mysql'));
    if not Provisioned then
      RaiseException('Не удалось инициализировать Java и MariaDB. Проверьте доступ к загрузкам и журнал установки. Код ' + IntToStr(Code) + '.');
  end;
end;

function GetCustomSetupExitCode(): Integer;
begin
  Result := 0;
  if not Provisioned then
    Result := 10;
end;

function InitializeUninstall(): Boolean;
var
  Code: Integer;
begin
  if not FileExists(ExpandConstant('{app}\.l2dex-installer')) or
    not FileExists(ExpandConstant('{app}\runtime\db.port')) then begin
    Result := True;
    Exit;
  end;
  Result := RunPowerShell('stop_all.ps1', '', Code);
  if not Result then begin
    if not UninstallSilent then
      MsgBox('Остановка L2Dex завершилась с ошибкой. Данные оставлены на месте.', mbError, MB_OK);
    Exit;
  end;
  if not UninstallSilent and DirExists(ExpandConstant('{app}\runtime\data')) then begin
    if MsgBox('Удалить базу MariaDB из этой установки? При удалении будут потеряны аккаунты, персонажи и предметы.', mbConfirmation,
      MB_YESNO or MB_DEFBUTTON2) = IDYES then begin
      Result := RunPowerShell('remove-server-data.ps1', '', Code);
      if not Result then
        MsgBox('Не удалось удалить выбранную базу данных. Удаление программы остановлено.', mbError, MB_OK);
    end;
  end;
end;
