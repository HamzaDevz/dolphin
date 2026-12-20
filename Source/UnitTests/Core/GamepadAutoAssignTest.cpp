// Copyright 2026 Dolphin Emulator Project
// SPDX-License-Identifier: GPL-2.0-or-later

#include <chrono>
#include <initializer_list>
#include <optional>
#include <string>
#include <utility>
#include <vector>

#include <gtest/gtest.h>

#include "Core/HW/GBAPadEmu.h"
#include "Core/HW/GCPad.h"
#include "Core/HW/GCPadEmu.h"
#include "Core/HW/SI/SI_Device.h"
#include "Core/HW/WiimoteEmu/Extension/Classic.h"
#include "Core/HW/WiimoteEmu/WiimoteEmu.h"
#include "InputCommon/ControlReference/ControlReference.h"
#include "InputCommon/ControllerEmu/Control/Control.h"
#include "InputCommon/ControllerEmu/ControlGroup/Attachments.h"
#include "InputCommon/ControllerEmu/ControlGroup/ControlGroup.h"
#include "InputCommon/ControllerInterface/ControllerInterface.h"
#include "InputCommon/ControllerInterface/CoreDevice.h"
#include "InputCommon/GamepadAutoAssign.h"

using InputCommon::GamepadHotplug;
using InputCommon::GamepadPlayers;

namespace
{
const std::string ODIN = "Android/1/Odin Controller";
const std::string XBOX = "Android/2/Xbox Wireless Controller";
const std::string DS4 = "Android/3/Wireless Controller";
const std::string LIC = "Android/4/Lic Pro Controller";
const std::string ADAPTER = "GCAdapter/0/GameCube Controller";
const std::vector<bool> ALL_PORTS = {true, true, true, true};

std::vector<std::string> Players(const GamepadPlayers& players)
{
  return {players.GetGamepad(0), players.GetGamepad(1), players.GetGamepad(2),
          players.GetGamepad(3)};
}

class FakeGamepad final : public ciface::Core::Device
{
public:
  class FakeInput final : public Input
  {
  public:
    explicit FakeInput(std::string name) : m_name(std::move(name)) {}
    std::string GetName() const override { return m_name; }
    ControlState GetState() const override { return 0; }

  private:
    std::string m_name;
  };

  explicit FakeGamepad(std::initializer_list<std::string> inputs)
      : FakeGamepad("Xbox Wireless Controller", inputs)
  {
  }
  // Built with parentheses: braces would read the name as one more input.
  FakeGamepad(std::string name, std::initializer_list<std::string> inputs) : m_name(std::move(name))
  {
    for (const std::string& input : inputs)
      AddInput(new FakeInput(input));
  }
  std::string GetName() const override { return m_name; }
  std::string GetSource() const override { return "Android"; }

private:
  std::string m_name;
};

// The Odin alone, as when a game starts.
GamepadPlayers OdinAlone()
{
  GamepadPlayers players(4);
  players.Refresh({ODIN}, ALL_PORTS, false);
  return players;
}

std::string Expression(const ControllerEmu::ControlGroup& group, int control)
{
  return group.controls[control]->control_ref->GetExpression();
}
}  // namespace

TEST(GamepadPlayers, TheOdinAloneIsPlayerOne)
{
  const GamepadPlayers players = OdinAlone();
  EXPECT_EQ(Players(players), (std::vector<std::string>{ODIN, "", "", ""}));
}

TEST(GamepadPlayers, AGamepadTakesPlayerOneFromTheOdin)
{
  GamepadPlayers players = OdinAlone();
  EXPECT_EQ(players.Join(XBOX, ALL_PORTS), 0);
  EXPECT_EQ(Players(players), (std::vector<std::string>{XBOX, "", "", ""}));
}

TEST(GamepadPlayers, TheNextGamepadsTakeTheNextPlayers)
{
  GamepadPlayers players = OdinAlone();
  EXPECT_EQ(players.Join(XBOX, ALL_PORTS), 0);
  EXPECT_EQ(players.Join(DS4, ALL_PORTS), 1);
  EXPECT_EQ(players.Join(ADAPTER, ALL_PORTS), 2);
  EXPECT_EQ(players.Join(LIC, ALL_PORTS), 3);
  EXPECT_EQ(players.Join("Android/5/Other", ALL_PORTS), std::nullopt);
}

TEST(GamepadPlayers, AGamepadThatPlaysDoesNotMove)
{
  GamepadPlayers players = OdinAlone();
  EXPECT_EQ(players.Join(ODIN, ALL_PORTS), std::nullopt);
  players.Join(XBOX, ALL_PORTS);
  EXPECT_EQ(players.Join(XBOX, ALL_PORTS), std::nullopt);
  EXPECT_EQ(Players(players), (std::vector<std::string>{XBOX, "", "", ""}));
}

TEST(GamepadPlayers, TheOdinTakesPlayerOneBackWhenNoOneElsePlays)
{
  GamepadPlayers players = OdinAlone();
  players.Join(XBOX, ALL_PORTS);
  EXPECT_EQ(players.Join(ODIN, ALL_PORTS), 0);
  EXPECT_EQ(Players(players), (std::vector<std::string>{ODIN, "", "", ""}));
}

TEST(GamepadPlayers, TheOdinJoinsAfterTheOthers)
{
  GamepadPlayers players = OdinAlone();
  players.Join(XBOX, ALL_PORTS);
  players.Join(DS4, ALL_PORTS);
  EXPECT_EQ(players.Join(ODIN, ALL_PORTS), 2);
}

TEST(GamepadPlayers, AGamepadTakesTheOdinsPlayerAfterTheOthers)
{
  GamepadPlayers players = OdinAlone();
  players.Join(XBOX, ALL_PORTS);
  players.Join(DS4, ALL_PORTS);
  players.Join(ODIN, ALL_PORTS);
  EXPECT_EQ(players.Join(ADAPTER, ALL_PORTS), 2);
  EXPECT_EQ(players.Join(LIC, ALL_PORTS), 3);
  EXPECT_EQ(Players(players), (std::vector<std::string>{XBOX, DS4, ADAPTER, LIC}));
}

TEST(GamepadPlayers, SkipsPortsThatTakeNoGamepad)
{
  GamepadPlayers players(4);
  const std::vector<bool> ports = {false, true, false, true};
  EXPECT_EQ(players.Join(XBOX, ports), 1);
  EXPECT_EQ(players.Join(DS4, ports), 3);
  EXPECT_EQ(players.Join(ODIN, ports), std::nullopt);
}

TEST(GamepadPlayers, FreesThePlayersWhoseGamepadWentAway)
{
  GamepadPlayers players = OdinAlone();
  players.Join(XBOX, ALL_PORTS);
  players.Join(DS4, ALL_PORTS);
  players.Join(ADAPTER, ALL_PORTS);
  EXPECT_EQ(players.Refresh({ODIN, XBOX, ADAPTER}, ALL_PORTS, false), (std::vector<int>{1}));
  EXPECT_EQ(Players(players), (std::vector<std::string>{XBOX, "", ADAPTER, ""}));
  EXPECT_EQ(players.Join(DS4, ALL_PORTS), 1);
}

TEST(GamepadPlayers, TheOdinTakesPlayerOneWhenItsGamepadWentAway)
{
  GamepadPlayers players = OdinAlone();
  players.Join(XBOX, ALL_PORTS);
  players.Join(DS4, ALL_PORTS);
  players.Join(ODIN, ALL_PORTS);
  EXPECT_EQ(players.Refresh({ODIN, DS4}, ALL_PORTS, false), (std::vector<int>{0, 2}));
  EXPECT_EQ(Players(players), (std::vector<std::string>{ODIN, DS4, "", ""}));
}

TEST(GamepadPlayers, TheOdinTakesPlayerOneWhenItLeavesTheDock)
{
  GamepadPlayers players = OdinAlone();
  players.Join(XBOX, ALL_PORTS);
  players.Join(DS4, ALL_PORTS);
  EXPECT_EQ(players.Refresh({ODIN, XBOX, DS4}, ALL_PORTS, false), (std::vector<int>{}));
  EXPECT_EQ(players.Refresh({ODIN, XBOX, DS4}, ALL_PORTS, true), (std::vector<int>{0}));
  EXPECT_EQ(Players(players), (std::vector<std::string>{ODIN, DS4, "", ""}));
}

TEST(GamepadPlayers, FreesThePortsThatNoLongerTakeAGamepad)
{
  GamepadPlayers players = OdinAlone();
  players.Join(XBOX, ALL_PORTS);
  players.Join(DS4, ALL_PORTS);
  EXPECT_EQ(players.Refresh({ODIN, XBOX, DS4}, {true, false, true, true}, false),
            (std::vector<int>{1}));
}

TEST(GamepadPlayers, NoOneIsPlayerOneWithoutTheOdin)
{
  GamepadPlayers players(4);
  EXPECT_EQ(players.Refresh({XBOX}, ALL_PORTS, false), (std::vector<int>{}));
  EXPECT_EQ(players.Join(XBOX, ALL_PORTS), 0);
}

TEST(GamepadPlayers, TellsGamepadsApart)
{
  EXPECT_TRUE(InputCommon::IsBuiltInGamepad(ODIN));
  EXPECT_TRUE(InputCommon::IsBuiltInGamepad("Android/0/Odin Controller"));
  EXPECT_FALSE(InputCommon::IsBuiltInGamepad(XBOX));
  EXPECT_FALSE(InputCommon::IsBuiltInGamepad("Odin Controller"));
  EXPECT_TRUE(InputCommon::IsSameKindOfGamepad(DS4, "Android/7/Wireless Controller"));
  EXPECT_FALSE(InputCommon::IsSameKindOfGamepad(DS4, XBOX));
  EXPECT_FALSE(InputCommon::IsSameKindOfGamepad("", ""));
}

TEST(GamepadPlayers, MapsTheInputsTheGamepadHas)
{
  const FakeGamepad gamepad{"Button A", "Axis 22+"};
  EXPECT_EQ(InputCommon::AnyInputOf(gamepad, {"Axis 18+", "Axis 22+", "Button A"}),
            "`Axis 22+` | `Button A`");
  EXPECT_EQ(InputCommon::AnyInputOf(gamepad, {"Button L3"}), "");
}

TEST(GamepadHotplug, SettlesOnceAfterTheDevicesStopChanging)
{
  using namespace std::chrono_literals;
  GamepadHotplug hotplug;
  const auto t = GamepadHotplug::Clock::now();
  EXPECT_FALSE(hotplug.TakeSettled(t));
  hotplug.DevicesChanged(t);
  hotplug.DevicesChanged(t + 90ms);
  EXPECT_FALSE(hotplug.TakeSettled(t + 500ms));
  EXPECT_TRUE(hotplug.TakeSettled(t + 590ms));
  EXPECT_FALSE(hotplug.TakeSettled(t + 1s));
}

// The Odin reports the Nintendo layout: "Button A" on the right, "Button B" at the bottom,
// "Button X" on top, "Button Y" on the left. The other gamepads report the Xbox one: "Button A" at
// the bottom, "Button B" on the right, "Button X" on the left, "Button Y" on top.
TEST(GamepadDefaults, PlayerTwoFindsTheGameCubeButtonsWherePlayerOneHasThem)
{
  const FakeGamepad odin(std::string(InputCommon::BUILT_IN_GAMEPAD),
                         {"Button A", "Button B", "Button X", "Button Y"});
  const FakeGamepad xbox{"Button A", "Button B", "Button X", "Button Y"};
  GCPad player_1(0);
  GCPad player_2(1);
  player_1.LoadGamepadDefaults(g_controller_interface, odin);
  player_2.LoadGamepadDefaults(g_controller_interface, xbox);

  const auto& odin_buttons = *player_1.GetGroup(PadGroup::Buttons);
  EXPECT_EQ(Expression(odin_buttons, 0), "`Button A`");  // A on the right
  EXPECT_EQ(Expression(odin_buttons, 1), "`Button B`");  // B at the bottom
  EXPECT_EQ(Expression(odin_buttons, 2), "`Button X`");  // X on top
  EXPECT_EQ(Expression(odin_buttons, 3), "`Button Y`");  // Y on the left

  const auto& xbox_buttons = *player_2.GetGroup(PadGroup::Buttons);
  EXPECT_EQ(Expression(xbox_buttons, 0), "`Button B`");
  EXPECT_EQ(Expression(xbox_buttons, 1), "`Button A`");
  EXPECT_EQ(Expression(xbox_buttons, 2), "`Button Y`");
  EXPECT_EQ(Expression(xbox_buttons, 3), "`Button X`");
}

TEST(GamepadDefaults, PlayerTwoFindsTheWiiRemoteButtonsWherePlayerOneHasThem)
{
  const FakeGamepad odin(std::string(InputCommon::BUILT_IN_GAMEPAD),
                         {"Button A", "Button B", "Button X", "Button Y", "Axis 22+", "Button R2"});
  const FakeGamepad xbox{"Button A", "Button B", "Button X", "Button Y",
                         "Axis 18+", "Axis 22+", "Button R2"};
  WiimoteEmu::Wiimote player_1(0);
  WiimoteEmu::Wiimote player_2(1);
  player_1.LoadGamepadDefaults(g_controller_interface, odin);
  player_2.LoadGamepadDefaults(g_controller_interface, xbox);

  const auto& odin_buttons = *player_1.GetWiimoteGroup(WiimoteEmu::WiimoteGroup::Buttons);
  EXPECT_EQ(Expression(odin_buttons, 0), "`Button A`");  // A on the right
  EXPECT_EQ(Expression(odin_buttons, 1), "`Button B` | `Axis 22+` | `Button R2`");  // B, bottom too
  EXPECT_EQ(Expression(odin_buttons, 2), "`Button X`");                             // 1 on top
  EXPECT_EQ(Expression(odin_buttons, 3), "`Button Y`");                             // 2 on the left

  const auto& xbox_buttons = *player_2.GetWiimoteGroup(WiimoteEmu::WiimoteGroup::Buttons);
  EXPECT_EQ(Expression(xbox_buttons, 0), "`Button B`");
  EXPECT_EQ(Expression(xbox_buttons, 1), "`Button A` | `Axis 18+` | `Axis 22+` | `Button R2`");
  EXPECT_EQ(Expression(xbox_buttons, 2), "`Button Y`");
  EXPECT_EQ(Expression(xbox_buttons, 3), "`Button X`");
}

TEST(GamepadDefaults, LeavesUnmappedTheFaceButtonsAGamepadLacks)
{
  const FakeGamepad gamepad{"Button A"};
  GCPad pad(1);
  pad.LoadGamepadDefaults(g_controller_interface, gamepad);

  const auto& buttons = *pad.GetGroup(PadGroup::Buttons);
  EXPECT_EQ(Expression(buttons, 0), "");            // A: no button on the right
  EXPECT_EQ(Expression(buttons, 1), "`Button A`");  // B at the bottom
}

// Four Swords Adventures: every player plays on the Game Boy Advance plugged in their port.
TEST(GamepadPorts, AnEmulatedGBATakesAGamepad)
{
  using namespace SerialInterface;
  EXPECT_TRUE(Pad::PortTakesGamepad(SIDEVICE_GC_GBA_EMULATED, false));
  EXPECT_TRUE(Pad::PortTakesGamepad(SIDEVICE_GC_CONTROLLER, false));
  EXPECT_TRUE(Pad::PortTakesGamepad(SIDEVICE_NONE, false));
  EXPECT_FALSE(Pad::PortTakesGamepad(SIDEVICE_GC_GBA, false));  // a real GBA, over the network
  EXPECT_FALSE(Pad::PortTakesGamepad(SIDEVICE_GC_KEYBOARD, false));
}

// The adapter's controllers skip the gamepad mappings, so they could not play a GBA.
TEST(GamepadPorts, AnAdapterControllerTakesNoEmulatedGBA)
{
  using namespace SerialInterface;
  EXPECT_FALSE(Pad::PortTakesGamepad(SIDEVICE_GC_GBA_EMULATED, true));
  EXPECT_TRUE(Pad::PortTakesGamepad(SIDEVICE_GC_CONTROLLER, true));
  EXPECT_TRUE(Pad::PortTakesGamepad(SIDEVICE_NONE, true));
}

TEST(GamepadPlayers, FourGamepadsPlayTheFourEmulatedGBAs)
{
  const std::string OTHER = "Android/5/Other";
  std::vector<bool> ports;
  for (int i = 0; i < 4; ++i)
    ports.push_back(Pad::PortTakesGamepad(SerialInterface::SIDEVICE_GC_GBA_EMULATED, false));

  GamepadPlayers players(4);
  EXPECT_EQ(players.Refresh({ODIN, XBOX, DS4, LIC, OTHER}, ports, false), (std::vector<int>{0}));
  EXPECT_EQ(players.Join(XBOX, ports), 0);
  EXPECT_EQ(players.Join(DS4, ports), 1);
  EXPECT_EQ(players.Join(LIC, ports), 2);
  EXPECT_EQ(players.Join(OTHER, ports), 3);
  // The GBA ports keep their players.
  EXPECT_EQ(players.Refresh({ODIN, XBOX, DS4, LIC, OTHER}, ports, false), (std::vector<int>{}));
  EXPECT_EQ(Players(players), (std::vector<std::string>{XBOX, DS4, LIC, OTHER}));
}

// The GBA's A sits on the right and its B at the bottom: they take the gamepad's right and bottom
// face buttons, like the GameCube controller's A and B.
TEST(GamepadDefaults, PlayerTwoFindsTheGBAButtonsWherePlayerOneHasThem)
{
  const FakeGamepad odin(std::string(InputCommon::BUILT_IN_GAMEPAD),
                         {"Button A", "Button B", "Button L1", "Button R1", "Select", "Start"});
  const FakeGamepad xbox{"Button A", "Button B", "Button L1", "Button R1", "Select", "Start"};
  GBAPad player_1(0);
  GBAPad player_2(1);
  player_1.LoadGamepadDefaults(g_controller_interface, odin);
  player_2.LoadGamepadDefaults(g_controller_interface, xbox);

  const auto& odin_buttons = *player_1.GetGroup(GBAPadGroup::Buttons);
  EXPECT_EQ(Expression(odin_buttons, 0), "`Button B`");  // B at the bottom
  EXPECT_EQ(Expression(odin_buttons, 1), "`Button A`");  // A on the right
  EXPECT_EQ(Expression(odin_buttons, 2), "`Button L1`");  // L
  EXPECT_EQ(Expression(odin_buttons, 3), "`Button R1`");  // R
  EXPECT_EQ(Expression(odin_buttons, 4), "`Select`");
  EXPECT_EQ(Expression(odin_buttons, 5), "`Start`");

  const auto& xbox_buttons = *player_2.GetGroup(GBAPadGroup::Buttons);
  EXPECT_EQ(Expression(xbox_buttons, 0), "`Button A`");
  EXPECT_EQ(Expression(xbox_buttons, 1), "`Button B`");
  EXPECT_EQ(Expression(xbox_buttons, 2), "`Button L1`");
  EXPECT_EQ(Expression(xbox_buttons, 3), "`Button R1`");
  EXPECT_EQ(Expression(xbox_buttons, 4), "`Select`");
  EXPECT_EQ(Expression(xbox_buttons, 5), "`Start`");
}

// Link walks with the GBA's D-Pad: the gamepad's D-Pad and its left stick both move him.
TEST(GamepadDefaults, TheGBADPadFollowsTheHatAndTheLeftStick)
{
  const FakeGamepad gamepad{"Axis 16-", "Axis 16+", "Axis 15-", "Axis 15+",
                            "Axis 1-",  "Axis 1+",  "Axis 0-",  "Axis 0+"};
  GBAPad pad(1);
  pad.LoadGamepadDefaults(g_controller_interface, gamepad);

  const auto& dpad = *pad.GetGroup(GBAPadGroup::DPad);
  EXPECT_EQ(Expression(dpad, 0), "`Axis 16-` | `Axis 1-`");  // Up
  EXPECT_EQ(Expression(dpad, 1), "`Axis 16+` | `Axis 1+`");  // Down
  EXPECT_EQ(Expression(dpad, 2), "`Axis 15-` | `Axis 0-`");  // Left
  EXPECT_EQ(Expression(dpad, 3), "`Axis 15+` | `Axis 0+`");  // Right
}

TEST(GamepadDefaults, TheGBAPlaysOnTheGamepadThatJoined)
{
  const FakeGamepad xbox{"Button A"};
  GBAPad pad(2);
  pad.LoadGamepadDefaults(g_controller_interface, xbox);
  EXPECT_EQ(pad.GetDefaultDevice().source, "Android");
  EXPECT_EQ(pad.GetDefaultDevice().name, "Xbox Wireless Controller");
}

TEST(GamepadDefaults, LeavesUnmappedTheGBAButtonsAGamepadLacks)
{
  const FakeGamepad gamepad{"Button A"};
  GBAPad pad(1);
  pad.LoadGamepadDefaults(g_controller_interface, gamepad);

  const auto& buttons = *pad.GetGroup(GBAPadGroup::Buttons);
  EXPECT_EQ(Expression(buttons, 0), "`Button A`");  // B at the bottom
  EXPECT_EQ(Expression(buttons, 1), "");            // A: no button on the right
  EXPECT_EQ(Expression(buttons, 5), "");            // Start
}

// A gamepad on the table plays the Classic Controller: it has no gyroscope to swing and its
// sticks are meant to drive a kart. Its long-held R3 still swaps the extension, now between
// the Nunchuk and the Classic Controller, and the Nunchuk stays wired for those games.
TEST(GamepadDefaults, AnExternalGamepadPlaysAClassicController)
{
  const FakeGamepad xbox{"Button A",  "Button B",  "Button X",  "Button Y", "Button L1",
                         "Button R1", "Button L2", "Button R2", "Select",   "Start",
                         "Button R3", "Axis 0-",   "Axis 0+",   "Axis 1-",  "Axis 1+",
                         "Axis 12-",  "Axis 12+",  "Axis 13-",  "Axis 13+", "Axis 15-",
                         "Axis 15+",  "Axis 16-",  "Axis 16+",  "Axis 18+", "Axis 22+"};
  WiimoteEmu::Wiimote player_2(1);
  player_2.LoadGamepadDefaults(g_controller_interface, xbox);

  EXPECT_EQ(player_2.GetAttachments()->GetSelectionSetting().GetInputReference().GetExpression(),
            "if(toggle(hold(`Button R3`, 1)), 1, 2)");  // long R3: Nunchuk. default: Classic

  const auto& buttons = *player_2.GetClassicGroup(WiimoteEmu::ClassicGroup::Buttons);
  EXPECT_EQ(Expression(buttons, 0), "`Button B`");   // A on the right, as the GameCube pad has it
  EXPECT_EQ(Expression(buttons, 1), "`Button A`");   // B at the bottom
  EXPECT_EQ(Expression(buttons, 2), "`Button Y`");   // X on top
  EXPECT_EQ(Expression(buttons, 3), "`Button X`");   // Y on the left
  EXPECT_EQ(Expression(buttons, 4), "`Button L1`");  // ZL
  EXPECT_EQ(Expression(buttons, 5), "`Button R1`");  // ZR
  EXPECT_EQ(Expression(buttons, 6), "`Select`");     // minus
  EXPECT_EQ(Expression(buttons, 7), "`Start`");      // plus

  const auto& left_stick = *player_2.GetClassicGroup(WiimoteEmu::ClassicGroup::LeftStick);
  EXPECT_EQ(Expression(left_stick, 0), "`Axis 1-`");
  EXPECT_EQ(Expression(left_stick, 1), "`Axis 1+`");
  EXPECT_EQ(Expression(left_stick, 2), "`Axis 0-`");
  EXPECT_EQ(Expression(left_stick, 3), "`Axis 0+`");

  const auto& dpad = *player_2.GetClassicGroup(WiimoteEmu::ClassicGroup::DPad);
  EXPECT_EQ(Expression(dpad, 0), "`Axis 16-`");
  EXPECT_EQ(Expression(dpad, 1), "`Axis 16+`");
  EXPECT_EQ(Expression(dpad, 2), "`Axis 15-`");
  EXPECT_EQ(Expression(dpad, 3), "`Axis 15+`");

  const auto& right_stick = *player_2.GetClassicGroup(WiimoteEmu::ClassicGroup::RightStick);
  EXPECT_EQ(Expression(right_stick, 0), "`Axis 13-`");
  EXPECT_EQ(Expression(right_stick, 1), "`Axis 13+`");
  EXPECT_EQ(Expression(right_stick, 2), "`Axis 12-`");
  EXPECT_EQ(Expression(right_stick, 3), "`Axis 12+`");

  const auto& triggers = *player_2.GetClassicGroup(WiimoteEmu::ClassicGroup::Triggers);
  EXPECT_EQ(Expression(triggers, 0), "`Button L2`");              // L: no axis, the button
  EXPECT_EQ(Expression(triggers, 1), "`Axis 18+` | `Axis 22+`");  // the analog axis drives R
  EXPECT_EQ(Expression(triggers, 2), "`Button L2`");
  EXPECT_EQ(Expression(triggers, 3), "`Axis 18+` | `Axis 22+`");
}

// Most Android gamepads report their right stick as Z/RZ rather than RX/RY: the Classic's
// right stick follows the same choice as the infrared pointer on those axes.
TEST(GamepadDefaults, AGamepadReportingItsRightStickAsZAndRZDrivesItOnThoseAxes)
{
  const FakeGamepad pad{"Button A", "Button B", "Button X", "Button Y", "Button R3",
                        "Axis 11-", "Axis 11+", "Axis 14-", "Axis 14+"};
  WiimoteEmu::Wiimote player_2(1);
  player_2.LoadGamepadDefaults(g_controller_interface, pad);

  const auto& right_stick = *player_2.GetClassicGroup(WiimoteEmu::ClassicGroup::RightStick);
  EXPECT_EQ(Expression(right_stick, 0), "`Axis 14-`");
  EXPECT_EQ(Expression(right_stick, 1), "`Axis 14+`");
  EXPECT_EQ(Expression(right_stick, 2), "`Axis 11-`");
  EXPECT_EQ(Expression(right_stick, 3), "`Axis 11+`");
}

// A gamepad without the stick button cannot swap extensions: it gets the Classic Controller
// outright, the one extension whose every control its buttons can reach.
TEST(GamepadDefaults, AGamepadWithoutR3IsGivenTheClassicControllerToStay)
{
  const FakeGamepad pad{"Button A",  "Button B",  "Button X", "Button Y",
                        "Button L1", "Button R1", "Select",   "Start"};
  WiimoteEmu::Wiimote player_2(1);
  player_2.LoadGamepadDefaults(g_controller_interface, pad);

  EXPECT_EQ(int(player_2.GetAttachments()->GetSelectedAttachment()),
            int(WiimoteEmu::ExtensionNumber::CLASSIC));
}

// The handheld's own gamepad keeps playing the Wii Remote held in hand: the Nunchuk as the
// extension, and the console's motion sensors for the wrist. It plays no Classic Controller.
TEST(GamepadDefaults, TheHandheldPadKeepsPlayingTheWiimoteInHand)
{
  const FakeGamepad odin(std::string(InputCommon::BUILT_IN_GAMEPAD),
                         {"Button A", "Button B", "Button X", "Button Y", "Button R3", "Axis 22+"});
  WiimoteEmu::Wiimote player_1(0);
  player_1.LoadGamepadDefaults(g_controller_interface, odin);

  EXPECT_EQ(player_1.GetAttachments()->GetSelectionSetting().GetInputReference().GetExpression(),
            "if(toggle(hold(`Button R3`, 1)), 0, 1)");  // Nunchuk, or unplugged
  const auto& classic_buttons = *player_1.GetClassicGroup(WiimoteEmu::ClassicGroup::Buttons);
  EXPECT_EQ(Expression(classic_buttons, 0), "");
}
