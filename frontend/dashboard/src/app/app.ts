import { Component } from '@angular/core';
import { RouterOutlet } from '@angular/router';

/**
 * The application root — TASK-138.
 *
 * Nothing but an outlet now. TASK-137 held the SB Admin shell here, which gave
 * every route the sidenav whether it wanted one or not; TASK-138 moved it to
 * ShellLayout so /login and /change-password can render on their own layout.
 *
 * The shell's state went with it. There is no dashboard state that belongs
 * above the route tree, so this class deliberately has none — if something
 * arrives here later, it is worth asking whether it belongs in ShellLayout
 * instead.
 */
@Component({
  imports: [RouterOutlet],
  selector: 'app-root',
  styleUrl: './app.scss',
  templateUrl: './app.html',
})
export class App {}
