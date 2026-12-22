// Mac web tabs: a WKWebView (Safari's engine, part of macOS) laid over the app's window. Called from WebKitPage.kt.
// After a change, from native/app/desktopApp (both chips in one file, kept in the repo like Windows' webview.dll):
//   clang -fobjc-arc -dynamiclib -O2 -arch arm64 -arch x86_64 -mmacosx-version-min=11.0 -framework Cocoa -framework WebKit \
//     -weak_framework Network -install_name @rpath/libzipweb.dylib src/main/objc/zipweb.m -o src/main/resources/webkit/libzipweb.dylib
#import <Cocoa/Cocoa.h>
#import <Network/Network.h>
#import <WebKit/WebKit.h>

typedef void (*zip_message)(int64_t id, const char *json); // on the main thread

@interface ZipWeb : NSObject <WKScriptMessageHandler, WKUIDelegate, WKNavigationDelegate>
@property WKWebView *view;
@property int64_t tab;
@property zip_message cb;
@end

@implementation ZipWeb
- (void)userContentController:(WKUserContentController *)c didReceiveScriptMessage:(WKScriptMessage *)m {
    if (self.cb && m.frameInfo.isMainFrame && [m.body isKindOfClass:NSString.class]) self.cb(self.tab, [m.body UTF8String]);
}
// Links for a new window open in the tab.
- (WKWebView *)webView:(WKWebView *)v createWebViewWithConfiguration:(WKWebViewConfiguration *)c
    forNavigationAction:(WKNavigationAction *)a windowFeatures:(WKWindowFeatures *)f {
    if (a.navigationType == WKNavigationTypeLinkActivated && a.request.URL) [v loadRequest:a.request];
    return nil;
}
- (void)webViewWebContentProcessDidTerminate:(WKWebView *)v { [v reload]; }
@end

static NSMutableDictionary<NSNumber *, ZipWeb *> *tabs; // main thread only

static void on_main(void (^f)(void)) { dispatch_async(dispatch_get_main_queue(), f); }

/// [window]: NSWindow*. [proxy_port] 0 = none (also below macOS 14, which can't give one page its own proxy).
void zipweb_open(int64_t id, void *window, const char *url, const char *js, int proxy_port, zip_message cb) {
    NSString *u = @(url), *script = @(js);
    NSWindow *w = (__bridge NSWindow *)window;
    on_main(^{
        if (!tabs) tabs = [NSMutableDictionary new];
        ZipWeb *z = [ZipWeb new];
        z.tab = id; z.cb = cb;
        WKWebViewConfiguration *c = [WKWebViewConfiguration new];
        c.applicationNameForUserAgent = @"Version/18.5 Safari/605.1.15"; // sites turn away a Safari with no version
        c.mediaTypesRequiringUserActionForPlayback = WKAudiovisualMediaTypeNone;
        if (@available(macOS 12.3, *)) c.preferences.elementFullscreenEnabled = YES;
        if (@available(macOS 14.0, *)) if (proxy_port > 0) {
            nw_endpoint_t e = nw_endpoint_create_host("127.0.0.1", [NSString stringWithFormat:@"%d", proxy_port].UTF8String);
            c.websiteDataStore.proxyConfigurations = @[nw_proxy_config_create_http_connect(e, nil)];
        }
        [c.userContentController addScriptMessageHandler:z name:@"zip"];
        [c.userContentController addUserScript:[[WKUserScript alloc] initWithSource:script
            injectionTime:WKUserScriptInjectionTimeAtDocumentStart forMainFrameOnly:YES]];
        z.view = [[WKWebView alloc] initWithFrame:NSZeroRect configuration:c];
        z.view.UIDelegate = z; z.view.navigationDelegate = z;
        z.view.allowsBackForwardNavigationGestures = YES;
        tabs[@(id)] = z;
        [w.contentView addSubview:z.view];
        [z.view loadRequest:[NSURLRequest requestWithURL:[NSURL URLWithString:u]]];
    });
}

/// In points from the top left of the window's content.
void zipweb_frame(int64_t id, double x, double y, double width, double height) {
    on_main(^{
        WKWebView *v = tabs[@(id)].view;
        if (!v || !v.superview) return;
        if (@available(macOS 13.0, *)) if (v.fullscreenState != WKFullscreenStateNotInFullscreen) return; // WebKit has it
        double top = v.superview.isFlipped ? y : v.superview.bounds.size.height - y - height;
        v.frame = NSMakeRect(x, top, width, height);
    });
}

void zipweb_eval(int64_t id, const char *js) {
    NSString *s = @(js);
    on_main(^{ [tabs[@(id)].view evaluateJavaScript:s completionHandler:nil]; });
}

void zipweb_close(int64_t id) {
    on_main(^{
        ZipWeb *z = tabs[@(id)];
        if (!z) return;
        z.cb = NULL;
        NSWindow *w = z.view.window;
        [z.view.configuration.userContentController removeScriptMessageHandlerForName:@"zip"]; // it retains z
        [z.view loadHTMLString:@"" baseURL:nil]; // sound stops now, not when WebKit lets go of the page
        [z.view removeFromSuperview];
        [tabs removeObjectForKey:@(id)];
        [w makeFirstResponder:w.contentView]; // the keyboard goes back to the app
    });
}
