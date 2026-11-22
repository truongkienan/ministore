import { Component } from '@angular/core';

/**
 * The contact strip above the navigation — TASK-120.
 *
 * The template's own name for it is nothing; it is an unnamed
 * `<div class="py-1 bg-primary">` repeated verbatim at the top of all ten
 * pages. Calling it a top bar gives it one.
 *
 * THE CONTENT IS STILL THE TEMPLATE'S PLACEHOLDER — a phone number and an
 * email address that belong to nobody. They are left exactly as the template
 * had them rather than invented, because a made-up contact number on a
 * storefront is worse than an obviously fake one: the first looks real.
 * Whoever owns the shop's details replaces them.
 */
@Component({
  selector: 'app-top-bar',
  template: `
    <div class="py-1 bg-primary">
      <div class="container">
        <div class="row no-gutters d-flex align-items-start align-items-center px-md-0">
          <div class="col-lg-12 d-block">
            <div class="row d-flex">
              <div class="col-md pr-4 d-flex topper align-items-center">
                <div class="icon mr-2 d-flex justify-content-center align-items-center">
                  <span class="icon-phone2"></span>
                </div>
                <span class="text">+ 1235 2355 98</span>
              </div>

              <div class="col-md pr-4 d-flex topper align-items-center">
                <div class="icon mr-2 d-flex justify-content-center align-items-center">
                  <span class="icon-paper-plane"></span>
                </div>
                <span class="text">youremail&#64;email.com</span>
              </div>

              <div class="col-md-5 pr-4 d-flex topper align-items-center text-lg-right">
                <span class="text">3-5 Business days delivery &amp; Free Returns</span>
              </div>
            </div>
          </div>
        </div>
      </div>
    </div>
  `,
})
export class TopBar {}
