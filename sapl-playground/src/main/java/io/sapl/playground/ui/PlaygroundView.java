/*
 * Copyright (C) 2017-2026 Dominic Heutelbeck (dominic@heutelbeck.com)
 *
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.sapl.playground.ui;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.MissingNode;
import com.vaadin.flow.component.AttachEvent;
import com.vaadin.flow.component.ClientCallable;
import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.Composite;
import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.page.ColorScheme;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.checkbox.Checkbox;
import com.vaadin.flow.component.combobox.ComboBox;
import com.vaadin.flow.component.confirmdialog.ConfirmDialog;
import com.vaadin.flow.component.dependency.JavaScript;
import com.vaadin.flow.component.dependency.JsModule;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.grid.dataview.GridListDataView;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.H5;
import com.vaadin.flow.component.html.Image;
import com.vaadin.flow.component.html.NativeLabel;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.html.Pre;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.Text;
import com.vaadin.flow.component.icon.Icon;
import com.vaadin.flow.component.icon.IconFactory;
import com.vaadin.flow.component.icon.VaadinIcon;
import com.vaadin.flow.component.contextmenu.ContextMenu;
import com.vaadin.flow.component.notification.Notification;
import com.vaadin.flow.component.notification.NotificationVariant;
import com.vaadin.flow.component.orderedlayout.FlexComponent;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.splitlayout.SplitLayout;
import com.vaadin.flow.component.splitlayout.SplitLayout.Orientation;
import com.vaadin.flow.component.tabs.Tab;
import com.vaadin.flow.component.tabs.TabSheet;
import com.vaadin.flow.component.textfield.IntegerField;
import com.vaadin.flow.component.textfield.TextArea;
import com.vaadin.flow.component.textfield.TextField;
import com.vaadin.flow.data.selection.SelectionEvent;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import io.sapl.api.SaplVersion;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.DefaultDecision;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.ErrorHandling;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.VotingMode;
import io.sapl.compiler.document.Document;
import io.sapl.compiler.document.DocumentCompiler;
import io.sapl.compiler.document.TracedVote;
import io.sapl.compiler.document.Vote;
import io.sapl.pdp.SaplBuildInfo;
import io.sapl.pdp.interceptors.ReportBuilderUtil;
import io.sapl.pdp.interceptors.ReportTextRenderUtil;
import io.sapl.playground.config.PermalinkConfiguration;
import io.sapl.playground.domain.PermalinkService;
import io.sapl.playground.domain.PlaygroundPolicyDecisionPoint;
import io.sapl.playground.domain.PlaygroundValidator;
import io.sapl.playground.examples.Example;
import io.sapl.playground.examples.ExamplesCollection;
import io.sapl.playground.ui.components.DecisionsGrid;
import io.sapl.playground.ui.components.DocumentationDrawer;
import io.sapl.vaadin.DocumentChangedEvent;
import io.sapl.vaadin.Issue;
import io.sapl.vaadin.IssueSeverity;
import io.sapl.vaadin.ValidationFinishedEvent;
import io.sapl.vaadin.ValidationStatusDisplay;
import io.sapl.vaadin.lsp.JsonEditor;
import io.sapl.vaadin.lsp.JsonEditorConfiguration;
import io.sapl.vaadin.lsp.SaplEditorLsp;
import io.sapl.vaadin.lsp.SaplEditorLspConfiguration;
import io.sapl.vaadin.lsp.graph.JsonGraphVisualization;
import io.sapl.vaadin.theme.ThemeToggleButton;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import reactor.core.Disposable;

import java.io.Serial;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Interactive playground for testing SAPL policies. Provides editors for
 * policies, variables, and authorization
 * subscriptions, with real-time decision evaluation and visualization.
 */
@Slf4j
@Route("")
@PageTitle("SAPL Playground")
@JsModule("./copytoclipboard.js")
@JavaScript("./fragment-reader.js")
public final class PlaygroundView extends Composite<VerticalLayout> {
    @Serial
    private static final long serialVersionUID = SaplVersion.VERSION_UID;

    private static final int DEFAULT_BUFFER_SIZE     = 10;
    private static final int EXAMPLE_PREFIX_LENGTH   = 8;
    private static final int MAX_BUFFER_SIZE         = 50;
    private static final int MAX_CLIPBOARD_SIZE      = 10_000_000;
    private static final int MAX_DOCUMENT_SIZE_BYTES = 1_000_000;
    /*
     * Maximum length of URL fragment for permalink generation. Conservative limit
     * providing excellent cross-browser
     * compatibility. Modern browsers support much larger fragments: - Edge/Chrome:
     * 2MB total URL, 40M+ fragment tested
     * - Firefox: 65KB total, 1M+ fragment - Safari: 80KB total Current 64KB limit
     * ensures compatibility across all
     * browsers.
     */
    private static final int MAX_FRAGMENT_LENGTH     = 64_000;
    private static final int MAX_POLICY_TABS         = 20;
    private static final int MAX_TITLE_LENGTH        = 15;
    private static final int PERMALINK_PREFIX_LENGTH = 10;

    private static final double DECISIONS_PANEL_HEIGHT      = 40.0D;
    private static final double LEFT_PANEL_WIDTH            = 66.67D;
    private static final double SUBSCRIPTION_SECTION_HEIGHT = 35.0D;

    private static final String EDITOR_CONFIGURATION_ID = "playground";

    private static final String COLOR_GREEN  = "var(--aura-green)";
    private static final String COLOR_ORANGE = "var(--aura-orange)";
    private static final String COLOR_RED    = "var(--aura-red)";

    private static final String CSS_BACKGROUND_COLOR = "background-color";
    private static final String CSS_BORDER_BOTTOM    = "border-bottom";
    private static final String CSS_COLOR            = "color";
    private static final String CSS_FLEX_GROW        = "flex-grow";
    private static final String CSS_FONT_FAMILY      = "font-family";
    private static final String CSS_FONT_SIZE        = "font-size";
    private static final String CSS_FONT_WEIGHT      = "font-weight";
    private static final String CSS_GAP              = "gap";
    private static final String CSS_MARGIN           = "margin";
    private static final String CSS_MARGIN_LEFT      = "margin-left";
    private static final String CSS_MARGIN_RIGHT     = "margin-right";
    private static final String CSS_MARGIN_TOP       = "margin-top";
    private static final String CSS_MIN_HEIGHT       = "min-height";
    private static final String CSS_OVERFLOW         = "overflow";
    private static final String CSS_OVERFLOW_WRAP    = "overflow-wrap";
    private static final String CSS_PADDING          = "padding";
    private static final String CSS_POSITION         = "position";
    private static final String CSS_RIGHT            = "right";
    private static final String CSS_TOP              = "top";
    private static final String CSS_WHITE_SPACE      = "white-space";
    private static final String CSS_WIDTH            = "width";
    private static final String CSS_Z_INDEX          = "z-index";

    private static final String CSS_VALUE_ABSOLUTE            = "absolute";
    private static final String CSS_VALUE_AUTO                = "auto";
    private static final String CSS_VALUE_BREAK_WORD          = "break-word";
    private static final String CSS_VALUE_CONTRAST_5PCT       = "var(--sapl-contrast-5pct)";
    private static final String CSS_VALUE_CONTRAST_10PCT_LINE = "1px solid var(--sapl-contrast-10pct)";
    private static final String CSS_VALUE_ERROR_BG            = "#282a36";
    private static final String CSS_VALUE_ERROR_FG            = "#f8f8f2";
    private static final String CSS_VALUE_MONOSPACE           = "monospace";
    private static final String CSS_VALUE_ONE                 = "1";
    private static final String CSS_VALUE_ONE_EM              = "1em";
    private static final String CSS_VALUE_PADDING_BOTTOM_XS   = "0 0 0.25rem 0";
    private static final String CSS_VALUE_PRE_WRAP            = "pre-wrap";
    private static final String CSS_VALUE_SIZE_0_25EM         = "0.25em";
    private static final String CSS_VALUE_SIZE_0_875EM        = "0.875em";
    private static final String CSS_VALUE_SIZE_100            = "100";
    private static final String CSS_VALUE_SIZE_100PCT         = "100%";
    private static final String CSS_VALUE_SIZE_15PX           = "15px";
    private static final String CSS_VALUE_SIZE_200PX          = "200px";
    private static final String CSS_VALUE_SIZE_25PX           = "25px";
    private static final String CSS_VALUE_SIZE_600PX          = "600px";
    private static final String CSS_VALUE_SPACE_M             = "1rem";
    private static final String CSS_VALUE_SPACE_S             = "0.5rem";
    private static final String CSS_VALUE_SPACE_XS            = "0.25rem";
    private static final String CSS_VALUE_ZERO                = "0";

    private static final String FRAGMENT_PREFIX_EXAMPLE   = "example/";
    private static final String FRAGMENT_PREFIX_PERMALINK = "permalink/";

    private static final String ERROR_SUBSCRIPTION = "Subscription error: ";

    private static final String JS_COPY_TO_CLIPBOARD     = "window.copyToClipboard($0)";
    private static final String JS_GET_URL_FRAGMENT      = "return window.getUrlFragment()";
    private static final String JS_REFRESH_CODEMIRROR    = "if (this.editor && this.editor.refresh) { this.editor.refresh(); }";
    private static final String JS_SET_FRAGMENT_EXAMPLE  = "window.location.hash = 'example/' + $0";
    private static final String JS_SETUP_HASH_LISTENER   = """
            window.playgroundHashListener = function() {
                $0.$server.handleHashChange(window.location.hash.substring(1));
            };
            window.addEventListener('hashchange', window.playgroundHashListener);
            """;
    private static final String JS_CLEANUP_HASH_LISTENER = """
            if (window.playgroundHashListener) {
                window.removeEventListener('hashchange', window.playgroundHashListener);
                delete window.playgroundHashListener;
            }
            """;
    private static final String JS_DETECT_COLOR_SCHEME   = """
            var el = $0;
            function isDark() {
                var t = document.documentElement.getAttribute('data-theme');
                if (t) return t === 'dark';
                return window.matchMedia('(prefers-color-scheme: dark)').matches;
            }
            function notify() {
                el.dispatchEvent(new CustomEvent('host-theme', {detail: {dark: isDark()}}));
            }
            notify();
            new MutationObserver(notify)
                .observe(document.documentElement, {attributes: true, attributeFilter: ['data-theme']});
            window.matchMedia('(prefers-color-scheme: dark)').addEventListener('change', notify);
            """;

    private static final String LABEL_AUTO_CLEAR                 = "Auto Clear";
    private static final String LABEL_AUTHORIZATION_SUBSCRIPTION = "Authorization Subscription";
    private static final String LABEL_BUFFER                     = "Buffer";
    private static final String LABEL_CLOSE                      = "Close";
    private static final String LABEL_COMBINING_ALGORITHM        = "Combining Algorithm:";
    private static final String LABEL_COPY_TO_CLIPBOARD          = "Copy to Clipboard";
    private static final String LABEL_DECISIONS                  = "Decisions";
    private static final String LABEL_ERRORS                     = "Errors";
    private static final String LABEL_ERRORS_SEPARATOR           = "errors";
    private static final String LABEL_EXAMPLES                   = "Examples";
    private static final String LABEL_FOLLOW_LATEST_DECISION     = "Follow Latest";
    private static final String LABEL_FORMAT_JSON                = "Format JSON";
    private static final String LABEL_FORMAT_POLICY              = "Format Policy";
    private static final String LABEL_JSON                       = "JSON";
    private static final String LABEL_JSON_REPORT                = "JSON Report";
    private static final String LABEL_LOAD_EXAMPLE               = "Load Example";
    private static final String LABEL_NEW_POLICY                 = "+ New Policy";
    private static final String LABEL_OR                         = "or";
    private static final String LABEL_REPORT                     = "Report";
    private static final String LABEL_SAPL_HOMEPAGE              = "SAPL Homepage";
    private static final String LABEL_SAPL_LOGO                  = "SAPL Logo";
    private static final String LABEL_SCROLL_LOCK                = "Scroll Lock";
    private static final String LABEL_SHARE                      = "Share";
    private static final String LABEL_SHARE_PLAYGROUND_STATE     = "Share Playground State";
    private static final String LABEL_SUBSCRIBE                  = "Subscribe";
    private static final String LABEL_TRACE                      = "Trace";
    private static final String LABEL_TRACE_GRAPH                = "Trace Graph";
    private static final String LABEL_UNSUBSCRIBE                = "Unsubscribe";
    private static final String LABEL_VARIABLES                  = "Variables";

    private static final String MESSAGE_CANNOT_BE_EMPTY           = " cannot be empty";
    private static final String MESSAGE_CANNOT_FORMAT_JSON        = "Cannot format invalid JSON.";
    private static final String MESSAGE_CONTENT_COPIED            = "Content copied to clipboard.";
    private static final String MESSAGE_CONTENT_TOO_LARGE         = "Content too large to copy to clipboard";
    private static final String MESSAGE_DOCUMENT_TOO_LARGE        = "Document too large";
    private static final String MESSAGE_ERROR_READING_DECISION    = "Error reading decision:\n";
    private static final String MESSAGE_EXAMPLE_LOAD_CONFIRMATION = "This will replace current policies, subscription, and variables.";
    private static final String MESSAGE_EXAMPLE_TOO_MANY_POLICIES = "Example has too many policies. Maximum: ";
    private static final String MESSAGE_EXCEEDS_MAX_SIZE          = " exceeds maximum size of ";
    private static final String MESSAGE_FAILED_CREATE_PERMALINK   = "Failed to create shareable link: ";
    private static final String MESSAGE_FAILED_LOAD_PERMALINK     = "Failed to load permalink. Loading default state instead.";
    private static final String MESSAGE_FAILED_SUBSCRIBE          = "Failed to subscribe: ";
    private static final String MESSAGE_INVALID_SUBSCRIPTION      = "Invalid authorization subscription";
    private static final String MESSAGE_MAX_TABS_REACHED          = "Maximum number of policy tabs (";
    private static final String MESSAGE_NAME_COLLISION_PREFIX     = "Name collision: '";
    private static final String MESSAGE_NAME_COLLISION_SUFFIX     = "'";
    private static final String MESSAGE_NO_ERRORS                 = "No Errors";
    private static final String MESSAGE_REACHED_SUFFIX            = ") reached";
    private static final String MESSAGE_SHARE_EXPLANATION         = "Share this link to preserve and share the current playground state including all policies, subscription, variables, and combining algorithm.";
    private static final String MESSAGE_STATE_TOO_MANY_POLICIES   = "State has too many policies. Maximum: ";
    private static final String MESSAGE_SUFFIX_KB                 = "KB";

    private static final String POLICY_NAME_PREFIX  = "Policy ";
    private static final String POLICY_NAME_UNKNOWN = "unknown";

    private static final String TARGET_BLANK = "_blank";

    private static final String TOOLTIP_COPY_TO_CLIPBOARD      = "Copy to clipboard.";
    private static final String TOOLTIP_DECISIONS_INFO         = "PDP internal decisions. A client will only see distinct decisions. Here you can see also decisions based on new attributes or configurations for more detailed auditing.";
    private static final String TOOLTIP_CREATE_SHAREABLE_LINK  = "Create shareable link";
    private static final String TOOLTIP_FOLLOW_LATEST_ACTIVE   = "Follow Latest active. New decisions are automatically selected and displayed.";
    private static final String TOOLTIP_FOLLOW_LATEST_INACTIVE = "Follow Latest inactive. Selection remains on manually selected decision.";
    private static final String TOOLTIP_FORMAT_JSON            = "Format JSON.";
    private static final String TOOLTIP_FORMAT_POLICY          = "Format policy.";
    private static final String TOOLTIP_SCROLL_LOCK_ACTIVE     = "Scroll Lock active. Click to start automatically scrolling to last decision made.";
    private static final String TOOLTIP_SCROLL_LOCK_INACTIVE   = "Scroll Lock inactive. Click to stop automatically scrolling to last decision made.";
    private static final String TOOLTIP_START_SUBSCRIBING      = "Start subscribing with authorization subscription.";
    private static final String TOOLTIP_STOP_SUBSCRIBING       = "Stop Subscribing.";

    private static final String URL_SAPL_HOMEPAGE = "https://sapl.io";
    private static final String URL_HASH_PREFIX   = "#permalink/";

    private static final String DEFAULT_POLICY = """
            policy "new policy %d"%n\
            permit false%n\
            """;

    private final JsonMapper                              mapper;
    private final transient PlaygroundValidator           validator;
    private final transient DocumentationDrawer           documentationDrawer;
    private final transient PlaygroundPolicyDecisionPoint policyDecisionPoint;
    private final transient PermalinkService              permalinkService;
    private final transient PermalinkConfiguration        permalinkConfiguration;

    private final transient ArrayList<TracedVote> decisionBuffer = new ArrayList<>(MAX_BUFFER_SIZE);

    private TabSheet                leftTabSheet;
    private Tab                     variablesTab;
    private JsonEditor              variablesEditor;
    private ValidationStatusDisplay variablesValidationDisplay;

    private JsonEditor              subscriptionEditor;
    private ValidationStatusDisplay subscriptionValidationDisplay;
    private ValidationStatusDisplay pdpStatusDisplay;

    private Button                       playStopButton;
    private Button                       scrollLockButton;
    private IntegerField                 bufferSizeField;
    private DecisionsGrid                decisionsGrid;
    private GridListDataView<TracedVote> decisionsGridView;
    private Checkbox                     clearOnNewSubscriptionCheckBox;
    private Checkbox                     followLatestDecisionCheckbox;

    private JsonEditor             decisionJsonEditor;
    private JsonEditor             decisionJsonReportEditor;
    private JsonEditor             decisionJsonTraceEditor;
    private JsonGraphVisualization traceGraphVisualization;
    private Div                    errorsDisplayArea;
    private TextArea               reportTextArea;

    private ComboBox<VotingMode>      votingModeComboBox;
    private ComboBox<DefaultDecision> defaultDecisionComboBox;
    private ComboBox<ErrorHandling>   errorHandlingComboBox;

    private ThemeToggleButton    themeToggle;
    private boolean              isDarkMode           = false;
    private boolean              isScrollLockActive;
    private boolean              isFollowLatestDecisionActive;
    private String               currentErrorReportText;
    private volatile boolean     isSubscriptionActive = false;
    private transient Disposable activeSubscription;

    private final Map<Tab, PolicyTabContext> policyTabContexts = new LinkedHashMap<>();
    private final AtomicInteger              policyTabCounter  = new AtomicInteger(1);
    private final AtomicInteger              newPolicyCounter  = new AtomicInteger(1);

    /**
     * Container for policy tab components and state. Maintains references to UI
     * components and document metadata for
     * each policy tab. Used to coordinate updates between the editor, validation
     * display, and tab title.
     */
    private static class PolicyTabContext {
        SaplEditorLsp           editor;
        ValidationStatusDisplay validationDisplay;
        Icon                    statusIcon;
        Span                    titleLabel;
        String                  documentName;
        io.sapl.vaadin.Issue[]  lastValidationIssues;
        boolean                 lastHasErrors;

        PolicyTabContext(SaplEditorLsp editor,
                ValidationStatusDisplay validationDisplay,
                Icon statusIcon,
                Span titleLabel) {
            this.editor               = editor;
            this.validationDisplay    = validationDisplay;
            this.statusIcon           = statusIcon;
            this.titleLabel           = titleLabel;
            this.documentName         = POLICY_NAME_UNKNOWN;
            this.lastValidationIssues = new io.sapl.vaadin.Issue[0];
            this.lastHasErrors        = false;
        }
    }

    public PlaygroundView(JsonMapper mapper,
            PlaygroundPolicyDecisionPoint policyDecisionPoint,
            PlaygroundValidator validator,
            DocumentationDrawer documentationDrawer,
            PermalinkService permalinkService,
            PermalinkConfiguration permalinkConfiguration) {
        this.mapper                 = mapper;
        this.validator              = validator;
        this.policyDecisionPoint    = policyDecisionPoint;
        this.documentationDrawer    = documentationDrawer;
        this.permalinkService       = permalinkService;
        this.permalinkConfiguration = permalinkConfiguration;

        buildAndAddComponents();
        initializeDefaultValues();

        addDetachListener(event -> cleanup());
    }

    @Override
    protected void onAttach(AttachEvent attachEvent) {
        super.onAttach(attachEvent);
        checkInitialFragment();
        setupHashChangeListener();
        detectHostColorScheme(attachEvent);
    }

    /*
     * Cleans up resources when view is detached. Stops any active subscriptions to
     * prevent memory leaks.
     */
    private void cleanup() {
        stopSubscription();
        cleanupHashChangeListener();
    }

    /*
     * Sets default values for subscription and variables editors. Loads the default
     * time-based example on startup.
     */
    private void initializeDefaultValues() {
        val defaultExample = ExamplesCollection.DEFAULT_SETTINGS;

        subscriptionEditor.setDocument(defaultExample.subscription());
        variablesEditor.setDocument(defaultExample.variables());

        setCombiningAlgorithmQuietly(defaultExample.combiningAlgorithm());

        Tab firstTab = null;
        if (!defaultExample.policies().isEmpty()) {
            for (val policy : defaultExample.policies()) {
                val tab = createAndAddPolicyTab(policy);
                if (firstTab == null) {
                    firstTab = tab;
                }
            }
        }

        if (firstTab != null) {
            leftTabSheet.setSelectedTab(firstTab);
        }
    }

    /*
     * Builds the main component structure and adds to the view. Creates header,
     * main content area, and documentation
     * drawer toggle. Initializes scroll lock and follow latest decision states.
     */
    private void buildAndAddComponents() {
        val header = buildHeader();
        val main   = buildMainContent();

        getContent().setSizeFull();
        getContent().setPadding(false);
        getContent().setSpacing(false);
        getContent().addClassName("playground-main");

        getContent().add(header, main, documentationDrawer.getToggleButton());

        deactivateScrollLock();
        activateFollowLatestDecision();
    }

    /*
     * Handles new authorization decisions from the PDP. Ensures UI updates occur on
     * the UI thread.
     */
    private void handleNewDecisionOnUiThread(final TracedVote timestampedVote) {
        getUI().ifPresent(ui -> ui.access(() -> handleNewDecision(timestampedVote)));
    }

    /*
     * Creates the main content split layout.
     */
    private Component buildMainContent() {
        val mainSplit = new SplitLayout(buildLeftPanel(), buildRightPanel());
        mainSplit.setSizeFull();
        mainSplit.setSplitterPosition(LEFT_PANEL_WIDTH);
        return mainSplit;
    }

    /*
     * Creates the left panel containing policy and variables editors.
     */
    private Component buildLeftPanel() {
        val layout = new VerticalLayout();
        layout.setSizeFull();
        layout.setPadding(false);
        layout.setSpacing(false);

        leftTabSheet = new TabSheet();
        leftTabSheet.setSizeFull();

        variablesTab = createVariablesTab();
        leftTabSheet.add(variablesTab, createVariablesEditorLayout());

        val newPolicyButton = createNewPolicyButton();
        leftTabSheet.setSuffixComponent(newPolicyButton);

        leftTabSheet.addSelectedChangeListener(event -> refreshVariablesEditorIfSelected(event.getSelectedTab()));

        layout.add(leftTabSheet);
        return layout;
    }

    /*
     * Creates button for adding new policy tabs.
     */
    private Button createNewPolicyButton() {
        val button = new Button(LABEL_NEW_POLICY);
        button.addThemeVariants(ButtonVariant.LUMO_TERTIARY, ButtonVariant.LUMO_SMALL);
        button.addClickListener(event -> createNewPolicyTab());
        return button;
    }

    /*
     * Refreshes the variables editor when its tab is selected. Ensures the
     * CodeMirror editor properly reflows.
     */
    private void refreshVariablesEditorIfSelected(Tab selectedTab) {
        if (selectedTab == variablesTab && variablesEditor != null) {
            variablesEditor.getElement().executeJs(JS_REFRESH_CODEMIRROR);
        }
    }

    /*
     * Creates the right panel with subscription and decisions sections. Uses a
     * vertical split layout to allow resizing
     * the subscription section.
     */
    private Component buildRightPanel() {
        pdpStatusDisplay = new ValidationStatusDisplay();
        pdpStatusDisplay.setWidthFull();
        updatePdpStatusDisplay();

        val subscriptionSection = buildSubscriptionSection();
        val decisionsSection    = buildDecisionsSection();

        val rightPanel = new VerticalLayout();
        rightPanel.setSizeFull();
        rightPanel.setPadding(false);
        rightPanel.setSpacing(false);

        val rightSplitLayout = new SplitLayout(subscriptionSection, decisionsSection);
        rightSplitLayout.setSizeFull();
        rightSplitLayout.setOrientation(Orientation.VERTICAL);
        rightSplitLayout.setSplitterPosition(SUBSCRIPTION_SECTION_HEIGHT);

        rightPanel.add(pdpStatusDisplay, rightSplitLayout);
        rightPanel.setFlexGrow(0, pdpStatusDisplay);
        rightPanel.setFlexGrow(1, rightSplitLayout);

        return rightPanel;
    }

    /*
     * Creates the authorization subscription section.
     */
    private Component buildSubscriptionSection() {
        val container = new VerticalLayout();
        container.setSizeFull();
        container.setPadding(false);
        container.setSpacing(false);
        container.getStyle().set(CSS_PADDING, CSS_VALUE_SPACE_M).set(CSS_OVERFLOW, CSS_VALUE_AUTO);

        subscriptionValidationDisplay = new ValidationStatusDisplay();
        subscriptionValidationDisplay.setWidthFull();

        val header = new H5(LABEL_AUTHORIZATION_SUBSCRIPTION);
        header.getStyle().set(CSS_MARGIN, CSS_VALUE_ONE).set(CSS_PADDING, CSS_VALUE_PADDING_BOTTOM_XS)
                .set(CSS_BORDER_BOTTOM, CSS_VALUE_CONTRAST_10PCT_LINE);

        subscriptionEditor = createSubscriptionEditor();
        subscriptionEditor.getStyle().set(CSS_MARGIN_TOP, CSS_VALUE_SPACE_XS);

        val controlsLayout = createSubscriptionControlsLayout();
        controlsLayout.getStyle().set(CSS_MARGIN_TOP, CSS_VALUE_SPACE_XS);

        container.add(header, subscriptionEditor, controlsLayout);
        container.setFlexGrow(1, subscriptionEditor);

        return container;
    }

    /*
     * Creates controls layout for subscription editor.
     */
    private Component createSubscriptionControlsLayout() {
        val layout = new HorizontalLayout();
        layout.setWidthFull();
        layout.setPadding(false);
        layout.setSpacing(true);
        layout.setAlignItems(FlexComponent.Alignment.CENTER);

        val formatButton = createFormatJsonButton(() -> formatJsonEditorLsp(subscriptionEditor));
        layout.add(formatButton, subscriptionValidationDisplay);
        layout.setFlexGrow(1, subscriptionValidationDisplay);

        return layout;
    }

    /*
     * Creates the decisions section with grid and inspector.
     */
    private Component buildDecisionsSection() {
        val container = new VerticalLayout();
        container.setSizeFull();
        container.setPadding(false);
        container.setSpacing(false);
        container.getStyle().set(CSS_PADDING, CSS_VALUE_SPACE_M);

        val headerLayout = new HorizontalLayout();
        headerLayout.setWidthFull();
        headerLayout.setJustifyContentMode(FlexComponent.JustifyContentMode.BETWEEN);
        headerLayout.setAlignItems(FlexComponent.Alignment.CENTER);
        headerLayout.getStyle().set(CSS_MARGIN, CSS_VALUE_ONE).set(CSS_PADDING, CSS_VALUE_PADDING_BOTTOM_XS)
                .set(CSS_BORDER_BOTTOM, CSS_VALUE_CONTRAST_10PCT_LINE);

        val header = new H5(LABEL_DECISIONS);
        header.getStyle().set(CSS_MARGIN, CSS_VALUE_ZERO);

        val infoIcon = VaadinIcon.INFO_CIRCLE.create();
        infoIcon.setSize(CSS_VALUE_SIZE_15PX);
        infoIcon.setColor("var(--vaadin-text-color-secondary)");
        infoIcon.setTooltipText(TOOLTIP_DECISIONS_INFO);

        headerLayout.add(header, infoIcon);

        decisionsGrid     = new DecisionsGrid();
        decisionsGridView = decisionsGrid.setItems(decisionBuffer);
        decisionsGrid.addSelectionListener(this::handleDecisionSelected);
        decisionsGrid.getStyle().set(CSS_MARGIN_TOP, CSS_VALUE_SPACE_XS);

        val inspectorLayout = new VerticalLayout();
        inspectorLayout.setSizeFull();
        inspectorLayout.setPadding(false);
        inspectorLayout.setSpacing(false);

        val controlButtons = buildControlButtons();
        val detailsView    = buildDecisionDetailsView();

        inspectorLayout.add(controlButtons, detailsView);
        inspectorLayout.setFlexGrow(0, controlButtons);
        inspectorLayout.setFlexGrow(1, detailsView);

        val splitLayout = new SplitLayout(decisionsGrid, inspectorLayout);
        splitLayout.setSizeFull();
        splitLayout.setSplitterPosition(DECISIONS_PANEL_HEIGHT);
        splitLayout.setOrientation(Orientation.VERTICAL);

        container.add(headerLayout, splitLayout);
        return container;
    }

    /*
     * Creates the subscription JSON editor.
     */
    private JsonEditor createSubscriptionEditor() {
        val editor = createJsonEditorLsp(true);
        editor.setWidthFull();
        editor.setHeight(CSS_VALUE_SIZE_200PX);
        editor.addDocumentChangedListener(this::handleSubscriptionDocumentChanged);
        return editor;
    }

    /*
     * Handles changes to the subscription document.
     */
    private void handleSubscriptionDocumentChanged(DocumentChangedEvent event) {
        if (hasInvalidDocumentSize(event.getNewValue(), "Subscription")) {
            return;
        }

        val validationResult = validator.validateAuthorizationSubscription(event.getNewValue());
        updateSubscriptionValidation(validationResult);

        if (Boolean.TRUE.equals(clearOnNewSubscriptionCheckBox.getValue())) {
            clearDecisionBuffer();
        }

        resubscribeIfActive();
    }

    /*
     * Updates subscription validation display based on validation result.
     */
    private void updateSubscriptionValidation(io.sapl.playground.domain.ValidationResult result) {
        if (result.isValid()) {
            subscriptionValidationDisplay.setIssues(List.of());
        } else {
            val issue = new Issue(result.message(), IssueSeverity.ERROR, null, null, null, null);
            subscriptionValidationDisplay.setIssues(List.of(issue));
        }
    }

    /*
     * Checks if document size exceeds limits.
     */
    private boolean hasInvalidDocumentSize(String document, String documentType) {
        if (document == null || document.isEmpty()) {
            showNotification(documentType + MESSAGE_CANNOT_BE_EMPTY);
            return true;
        }

        if (document.length() > MAX_DOCUMENT_SIZE_BYTES) {
            val sizeInKb = MAX_DOCUMENT_SIZE_BYTES / 1024;
            showNotification(documentType + MESSAGE_EXCEEDS_MAX_SIZE + sizeInKb + MESSAGE_SUFFIX_KB);
            return true;
        }

        return false;
    }

    /*
     * Clears the decision buffer and refreshes the grid.
     */
    private void clearDecisionBuffer() {
        decisionBuffer.clear();
        decisionsGridView.refreshAll();
    }

    /*
     * Resubscribes to PDP if subscription is active.
     */
    private void resubscribeIfActive() {
        if (isSubscriptionActive) {
            subscribe();
        }
    }

    /*
     * Formats JSON content in an editor.
     */
    private void formatJsonEditorLsp(JsonEditor editor) {
        val jsonString = editor.getDocument();
        try {
            val json = mapper.readTree(jsonString);
            if (json instanceof MissingNode) {
                showNotification(MESSAGE_CANNOT_FORMAT_JSON);
                return;
            }
            val formattedJson = mapper.writerWithDefaultPrettyPrinter().writeValueAsString(json);
            editor.setDocument(formattedJson);
        } catch (JacksonException exception) {
            showNotification(MESSAGE_CANNOT_FORMAT_JSON);
        }
    }

    /*
     * Shows a notification message to the user.
     */
    private void showNotification(String message) {
        Notification.show(message);
    }

    /*
     * Creates control buttons for decision playback and behavior.
     */
    private Component buildControlButtons() {
        val layout = new HorizontalLayout();
        layout.setPadding(false);
        layout.setSpacing(true);
        layout.setAlignItems(FlexComponent.Alignment.CENTER);
        layout.getStyle().set(CSS_PADDING, CSS_VALUE_SPACE_XS).set(CSS_BORDER_BOTTOM, CSS_VALUE_CONTRAST_10PCT_LINE);

        playStopButton   = createPlayStopButton();
        scrollLockButton = createScrollLockButton();
        bufferSizeField  = createBufferSizeField();

        clearOnNewSubscriptionCheckBox = new Checkbox(LABEL_AUTO_CLEAR);
        clearOnNewSubscriptionCheckBox.setValue(false);

        followLatestDecisionCheckbox = createFollowLatestDecisionCheckbox();

        val bufferLabel = new NativeLabel(LABEL_BUFFER);

        layout.add(playStopButton, scrollLockButton, bufferLabel, bufferSizeField, clearOnNewSubscriptionCheckBox,
                followLatestDecisionCheckbox);
        return layout;
    }

    /*
     * Creates the play/stop button.
     */
    private Button createPlayStopButton() {
        val button = new Button(VaadinIcon.PLAY.create());
        button.addThemeVariants(ButtonVariant.LUMO_ICON);
        button.setAriaLabel(LABEL_SUBSCRIBE);
        button.setTooltipText(TOOLTIP_START_SUBSCRIBING);
        button.addClickListener(event -> togglePlayStop());
        return button;
    }

    /*
     * Creates the scroll lock button.
     */
    private Button createScrollLockButton() {
        val button = new Button(VaadinIcon.UNLOCK.create());
        button.addClickListener(event -> toggleScrollLock());
        return button;
    }

    /*
     * Creates the follow latest decision checkbox. When checked, new decisions are
     * automatically selected and
     * displayed.
     */
    private Checkbox createFollowLatestDecisionCheckbox() {
        val checkbox = new Checkbox(LABEL_FOLLOW_LATEST_DECISION);
        checkbox.setValue(true);
        checkbox.addValueChangeListener(event -> handleFollowLatestDecisionChange(event.getValue()));
        return checkbox;
    }

    /*
     * Handles changes to the follow latest decision checkbox state. Updates
     * traced state and button tooltip.
     */
    private void handleFollowLatestDecisionChange(Boolean followLatest) {
        if (Boolean.TRUE.equals(followLatest)) {
            activateFollowLatestDecision();
        } else {
            deactivateFollowLatestDecision();
        }
    }

    /*
     * Activates follow latest decision mode. New decisions will be automatically
     * selected and displayed.
     */
    private void activateFollowLatestDecision() {
        isFollowLatestDecisionActive = true;
        followLatestDecisionCheckbox.setTooltipText(TOOLTIP_FOLLOW_LATEST_ACTIVE);
    }

    /*
     * Deactivates follow latest decision mode. Selection will remain on manually
     * selected decision.
     */
    private void deactivateFollowLatestDecision() {
        isFollowLatestDecisionActive = false;
        followLatestDecisionCheckbox.setTooltipText(TOOLTIP_FOLLOW_LATEST_INACTIVE);
    }

    /*
     * Creates the buffer size field with fixed width for proper display.
     */
    private IntegerField createBufferSizeField() {
        val field = new IntegerField();
        field.setMin(1);
        field.setMax(MAX_BUFFER_SIZE);
        field.setValue(DEFAULT_BUFFER_SIZE);
        field.setWidth("7em");
        field.setStepButtonsVisible(true);
        field.addValueChangeListener(event -> updateBufferSize(event.getValue()));
        return field;
    }

    /*
     * Toggles play/stop state of subscription.
     */
    private void togglePlayStop() {
        if (isSubscriptionActive) {
            stopSubscription();
        } else {
            startSubscription();
        }
    }

    /*
     * Toggles scroll lock state.
     */
    private void toggleScrollLock() {
        if (isScrollLockActive) {
            deactivateScrollLock();
        } else {
            activateScrollLock();
        }
    }

    /*
     * Starts subscription to PDP decisions.
     */
    private void startSubscription() {
        isSubscriptionActive = true;
        updatePlayStopButtonForActiveState();

        if (Boolean.TRUE.equals(clearOnNewSubscriptionCheckBox.getValue())) {
            clearDecisionBuffer();
        }

        subscribe();
    }

    /*
     * Stops active subscription to PDP.
     */
    private void stopSubscription() {
        if (activeSubscription != null && !activeSubscription.isDisposed()) {
            activeSubscription.dispose();
        }
        activeSubscription = null;

        isSubscriptionActive = false;
        updatePlayStopButtonForActiveState();
    }

    /*
     * Subscribes to PDP for authorization decisions. Creates a new subscription to
     * the policy decision point with the
     * current authorization subscription. Handles errors and completion gracefully.
     */
    private void subscribe() {
        disposeExistingSubscription();

        val authorizationSubscription = parseAuthorizationSubscriptionFromEditor();
        if (authorizationSubscription == null) {
            showNotification(MESSAGE_INVALID_SUBSCRIPTION);
            stopSubscription();
            return;
        }

        try {
            activeSubscription = policyDecisionPoint.decide(authorizationSubscription).subscribe(
                    this::handleNewDecisionOnUiThread, this::handleSubscriptionError, this::handleSubscriptionComplete);
        } catch (IllegalStateException | IllegalArgumentException exception) {
            log.error("Failed to create subscription", exception);
            stopSubscription();
            showNotification(MESSAGE_FAILED_SUBSCRIBE + exception.getMessage());
        }
    }

    /*
     * Disposes of existing subscription if present.
     */
    private void disposeExistingSubscription() {
        if (activeSubscription != null && !activeSubscription.isDisposed()) {
            activeSubscription.dispose();
        }
    }

    /*
     * Handles subscription errors from the PDP. Logs error and updates UI to inform
     * user.
     */
    private void handleSubscriptionError(Throwable error) {
        log.error("Error in PDP subscription", error);
        getUI().ifPresent(userInterface -> userInterface.access(() -> {
            stopSubscription();
            showNotification(ERROR_SUBSCRIPTION + error.getMessage());
        }));
    }

    /*
     * Handles subscription completion from the PDP. Cleans up subscription
     * reference.
     */
    private void handleSubscriptionComplete() {
        log.debug("PDP subscription completed");
        getUI().ifPresent(userInterface -> userInterface.access(() -> activeSubscription = null));
    }

    /*
     * Parses authorization subscription from editor content.
     */
    private AuthorizationSubscription parseAuthorizationSubscriptionFromEditor() {
        val subscriptionJson = subscriptionEditor.getDocument();
        try {
            return mapper.readValue(subscriptionJson, AuthorizationSubscription.class);
        } catch (JacksonException exception) {
            log.debug("Failed to parse authorization subscription: {}", exception.getMessage());
            return null;
        }
    }

    /*
     * Updates play/stop button appearance based on subscription state.
     */
    private void updatePlayStopButtonForActiveState() {
        if (isSubscriptionActive) {
            playStopButton.setIcon(VaadinIcon.STOP.create());
            playStopButton.setAriaLabel(LABEL_UNSUBSCRIBE);
            playStopButton.setTooltipText(TOOLTIP_STOP_SUBSCRIBING);
        } else {
            playStopButton.setIcon(VaadinIcon.PLAY.create());
            playStopButton.setAriaLabel(LABEL_SUBSCRIBE);
            playStopButton.setTooltipText(TOOLTIP_START_SUBSCRIBING);
        }
    }

    /*
     * Gets the current buffer size from the field.
     */
    private int getBufferSize() {
        val size = bufferSizeField.getValue();
        return size != null ? size : DEFAULT_BUFFER_SIZE;
    }

    /*
     * Updates buffer size and trims excess decisions.
     */
    private void updateBufferSize(Integer size) {
        if (size == null) {
            return;
        }

        while (decisionBuffer.size() > size) {
            decisionBuffer.removeFirst();
        }
        decisionsGridView.refreshAll();
    }

    /*
     * Activates scroll lock to prevent auto-scrolling.
     */
    private void activateScrollLock() {
        isScrollLockActive = true;
        scrollLockButton.setIcon(VaadinIcon.UNLOCK.create());
        scrollLockButton.setAriaLabel(LABEL_SCROLL_LOCK);
        scrollLockButton.setTooltipText(TOOLTIP_SCROLL_LOCK_INACTIVE);
    }

    /*
     * Deactivates scroll lock to enable auto-scrolling.
     */
    private void deactivateScrollLock() {
        isScrollLockActive = false;
        scrollLockButton.setIcon(VaadinIcon.LOCK.create());
        scrollLockButton.setAriaLabel(LABEL_SCROLL_LOCK);
        scrollLockButton.setTooltipText(TOOLTIP_SCROLL_LOCK_ACTIVE);
    }

    /*
     * Handles selection of decision in the grid.
     */
    private void handleDecisionSelected(SelectionEvent<Grid<TracedVote>, TracedVote> selection) {
        updateDecisionDetailsView(selection.getFirstSelectedItem());
    }

    /*
     * Updates the decision details view with selected decision.
     */
    private void updateDecisionDetailsView(Optional<TracedVote> maybeTracedVote) {
        if (maybeTracedVote.isEmpty()) {
            clearDecisionDetailsView();
            return;
        }

        val timestampedVote = maybeTracedVote.get();
        displayDecisionJson(timestampedVote);
        displayDecisionTrace(timestampedVote);
        displayDecisionReport(timestampedVote);
        displayDecisionErrors(timestampedVote);
    }

    /*
     * Displays decision JSON in the editor.
     */
    private void displayDecisionJson(TracedVote timestampedVote) {
        try {
            val json       = mapper.valueToTree(timestampedVote.vote().authorizationDecision());
            val prettyJson = mapper.writerWithDefaultPrettyPrinter().writeValueAsString(json);
            decisionJsonEditor.setDocument(prettyJson);
        } catch (JacksonException exception) {
            decisionJsonEditor.setDocument(MESSAGE_ERROR_READING_DECISION + timestampedVote);
        }
    }

    /*
     * Displays decision trace information.
     */
    private void displayDecisionTrace(TracedVote timestampedVote) {
        val trace = timestampedVote.vote().toTrace();
        decisionJsonTraceEditor.setDocument(ValueJsonMarshaller.toPrettyString(trace));
        traceGraphVisualization.setValueData(trace);
    }

    /*
     * Displays decision report information.
     */
    private void displayDecisionReport(TracedVote timestampedVote) {
        val subscription = parseAuthorizationSubscriptionFromEditor();
        val effectiveSub = subscription != null ? subscription : AuthorizationSubscription.of("", "", "");
        val report       = ReportBuilderUtil.extractReport(timestampedVote, "", effectiveSub);
        val reportValue  = ReportBuilderUtil.extractReportAsValue(timestampedVote, "", effectiveSub);

        decisionJsonReportEditor.setDocument(ValueJsonMarshaller.toPrettyString(reportValue));
        reportTextArea.setValue(ReportTextRenderUtil.textReport(report));
    }

    /*
     * Displays errors from the decision.
     */
    private void displayDecisionErrors(TracedVote timestampedVote) {
        val errors          = extractErrorsFromVote(timestampedVote.vote());
        val plainTextReport = buildAggregatedErrorReport(errors);

        errorsDisplayArea.removeAll();
        val pre = new Pre(plainTextReport);
        pre.getStyle().set(CSS_WHITE_SPACE, CSS_VALUE_PRE_WRAP).set(CSS_FONT_FAMILY, CSS_VALUE_MONOSPACE)
                .set(CSS_OVERFLOW, CSS_VALUE_AUTO).set(CSS_OVERFLOW_WRAP, CSS_VALUE_BREAK_WORD)
                .set(CSS_BACKGROUND_COLOR, CSS_VALUE_ERROR_BG).set(CSS_COLOR, CSS_VALUE_ERROR_FG)
                .set(CSS_PADDING, CSS_VALUE_ONE_EM);
        errorsDisplayArea.add(pre);

        currentErrorReportText = plainTextReport;
    }

    /*
     * Extracts all errors from a Vote by traversing the contributing votes tree.
     */
    private List<Value> extractErrorsFromVote(Vote vote) {
        val errors = new ArrayList<Value>();
        collectErrorsRecursively(vote, errors);
        return errors;
    }

    /*
     * Recursively collects errors from a vote and all its contributing votes.
     */
    private void collectErrorsRecursively(Vote vote, List<Value> accumulator) {
        for (val error : vote.errors()) {
            accumulator.add(Value.of(error.message()));
        }
        for (val childVote : vote.contributingVotes()) {
            collectErrorsRecursively(childVote, accumulator);
        }
    }

    /*
     * Clears all decision detail displays.
     */
    private void clearDecisionDetailsView() {
        decisionJsonEditor.setDocument("");
        decisionJsonTraceEditor.setDocument("");
        decisionJsonReportEditor.setDocument("");
        reportTextArea.setValue("");
        traceGraphVisualization.setJsonData("{}");
        errorsDisplayArea.removeAll();
        currentErrorReportText = "";
    }

    /*
     * Builds aggregated error report from collection of errors.
     */
    private String buildAggregatedErrorReport(List<Value> errors) {
        if (errors.isEmpty()) {
            return MESSAGE_NO_ERRORS;
        }

        val reportBuilder = new StringBuilder();
        for (var error : errors) {
            reportBuilder.append("- ").append(error).append('\n');
        }
        return reportBuilder.toString();
    }

    /*
     * Handles new decision by adding to buffer and updating display. If follow
     * latest decision is active, automatically
     * selects the new decision.
     */
    private void handleNewDecision(TracedVote timestampedVote) {
        decisionBuffer.add(timestampedVote);

        val bufferSize = getBufferSize();
        if (decisionBuffer.size() > bufferSize) {
            decisionBuffer.removeFirst();
        }

        decisionsGridView.refreshAll();

        if (isFollowLatestDecisionActive) {
            decisionsGrid.select(timestampedVote);
        }

        if (isScrollLockActive) {
            decisionsGrid.scrollToEnd();
        }
    }

    /*
     * Creates the decision details view with multiple tabs.
     */
    private Component buildDecisionDetailsView() {
        val tabSheet = new TabSheet();
        // The content part of the tab sheet scrolls by itself. An overflow on the tab
        // sheet would nest a second scroll container around it.
        tabSheet.setSizeFull();
        tabSheet.add(LABEL_JSON, createDecisionJsonTab());
        tabSheet.add(LABEL_ERRORS, createDecisionErrorsTab());
        tabSheet.add(LABEL_REPORT, createTextReportTab());
        tabSheet.add(LABEL_JSON_REPORT, createDecisionJsonReportTab());
        tabSheet.add(LABEL_TRACE, createDecisionJsonTraceTab());
        tabSheet.add(LABEL_TRACE_GRAPH, createTraceGraphTab());
        return tabSheet;
    }

    /*
     * Creates the decision JSON tab.
     */
    private Component createDecisionJsonTab() {
        decisionJsonEditor = createReadOnlyJsonEditorLsp();
        return createLayoutWithClipboard(decisionJsonEditor, decisionJsonEditor::getDocument);
    }

    /*
     * Creates the decision JSON report tab.
     */
    private Component createDecisionJsonReportTab() {
        decisionJsonReportEditor = createReadOnlyJsonEditorLsp();
        return createLayoutWithClipboard(decisionJsonReportEditor, decisionJsonReportEditor::getDocument);
    }

    /*
     * Creates the decision JSON trace tab.
     */
    private Component createDecisionJsonTraceTab() {
        decisionJsonTraceEditor = createReadOnlyJsonEditorLsp();
        return createLayoutWithClipboard(decisionJsonTraceEditor, decisionJsonTraceEditor::getDocument);
    }

    /*
     * Creates the trace graph visualization tab.
     */
    private Component createTraceGraphTab() {
        traceGraphVisualization = new JsonGraphVisualization();
        traceGraphVisualization.setSizeFull();
        traceGraphVisualization.setJsonData("{}");
        return traceGraphVisualization;
    }

    /*
     * Creates the text report tab.
     */
    private Component createTextReportTab() {
        reportTextArea = new TextArea();
        reportTextArea.setSizeFull();
        reportTextArea.setReadOnly(true);
        reportTextArea.getStyle().set(CSS_FONT_FAMILY, CSS_VALUE_MONOSPACE);
        return createLayoutWithClipboard(reportTextArea, reportTextArea::getValue);
    }

    /*
     * Creates the errors display tab.
     */
    private Component createDecisionErrorsTab() {
        errorsDisplayArea = new Div();
        errorsDisplayArea.setSizeFull();
        errorsDisplayArea.getStyle().set(CSS_OVERFLOW, CSS_VALUE_AUTO).set(CSS_MIN_HEIGHT, CSS_VALUE_SIZE_200PX);
        return createLayoutWithClipboard(errorsDisplayArea, () -> currentErrorReportText);
    }

    /*
     * Creates layout with component and clipboard button.
     */
    private Component createLayoutWithClipboard(Component component, Supplier<String> contentSupplier) {
        val layout = new HorizontalLayout();
        layout.setSizeFull();
        layout.setPadding(false);
        layout.add(component, createClipboardButton(contentSupplier));
        return layout;
    }

    /*
     * Creates clipboard copy button.
     */
    private Button createClipboardButton(Supplier<String> contentSupplier) {
        val button = new Button(VaadinIcon.CLIPBOARD.create());
        button.getStyle().set(CSS_POSITION, CSS_VALUE_ABSOLUTE).set(CSS_TOP, CSS_VALUE_SIZE_15PX)
                .set(CSS_RIGHT, CSS_VALUE_SIZE_25PX).set(CSS_Z_INDEX, CSS_VALUE_SIZE_100);
        button.setAriaLabel(TOOLTIP_COPY_TO_CLIPBOARD);
        button.setTooltipText(TOOLTIP_COPY_TO_CLIPBOARD);
        button.addClickListener(event -> copyToClipboard(contentSupplier.get()));
        return button;
    }

    /*
     * Copies content to clipboard using JavaScript.
     */
    private void copyToClipboard(String content) {
        if (content == null || content.length() > MAX_CLIPBOARD_SIZE) {
            showNotification(MESSAGE_CONTENT_TOO_LARGE);
            return;
        }

        UI.getCurrent().getPage().executeJs(JS_COPY_TO_CLIPBOARD, content);
        val notification = Notification.show(MESSAGE_CONTENT_COPIED);
        notification.addThemeVariants(NotificationVariant.LUMO_PRIMARY);
    }

    /*
     * Creates the variables tab with validation icon.
     */
    private Tab createVariablesTab() {
        val variablesValidationIcon = createIcon(VaadinIcon.CHECK_CIRCLE, COLOR_GREEN);
        variablesValidationIcon.setSize(CSS_VALUE_SIZE_0_875EM);
        variablesValidationIcon.getStyle().set(CSS_MARGIN_RIGHT, CSS_VALUE_SIZE_0_25EM);

        val label      = new Span(truncateTitle(LABEL_VARIABLES));
        val tabContent = new HorizontalLayout(variablesValidationIcon, label);
        tabContent.setSpacing(false);
        tabContent.setPadding(false);
        tabContent.setAlignItems(FlexComponent.Alignment.CENTER);

        return new Tab(tabContent);
    }

    /*
     * Creates the variables editor layout.
     */
    private Component createVariablesEditorLayout() {
        val layout = new VerticalLayout();
        layout.setSizeFull();
        layout.setPadding(false);
        layout.setSpacing(false);
        layout.getStyle().set(CSS_PADDING, CSS_VALUE_SPACE_S);

        variablesEditor = createJsonEditorLsp(true);
        variablesEditor.setSizeFull();
        variablesEditor.getStyle().set(CSS_MIN_HEIGHT, CSS_VALUE_ZERO);

        variablesValidationDisplay = new ValidationStatusDisplay();
        variablesValidationDisplay.setWidthFull();

        val controlsLayout = createVariablesControlsLayout();

        layout.add(variablesEditor, controlsLayout);
        layout.setFlexGrow(1, variablesEditor);
        layout.setFlexGrow(0, controlsLayout);

        variablesEditor.addDocumentChangedListener(this::handleVariablesDocumentChanged);

        return layout;
    }

    /*
     * Creates controls layout for variables editor.
     */
    private Component createVariablesControlsLayout() {
        val layout = new HorizontalLayout();
        layout.setWidthFull();
        layout.setPadding(false);
        layout.setSpacing(true);
        layout.setAlignItems(FlexComponent.Alignment.CENTER);

        val formatButton = createFormatJsonButton(() -> formatJsonEditorLsp(variablesEditor));
        layout.add(formatButton, variablesValidationDisplay);
        layout.setFlexGrow(1, variablesValidationDisplay);

        return layout;
    }

    /*
     * Creates format JSON button.
     */
    private Button createFormatJsonButton(Runnable formatAction) {
        val button = new Button(VaadinIcon.CURLY_BRACKETS.create());
        button.setAriaLabel(LABEL_FORMAT_JSON);
        button.setTooltipText(TOOLTIP_FORMAT_JSON);
        button.addThemeVariants(ButtonVariant.LUMO_TERTIARY_INLINE, ButtonVariant.LUMO_SMALL);
        button.getStyle().set("transform", "scale(0.65)");
        button.getStyle().set("transform-origin", "left center");
        button.addClickListener(event -> formatAction.run());
        return button;
    }

    /*
     * Creates format policy button.
     */
    private Button createFormatPolicyButton(SaplEditorLsp editor) {
        val button = new Button(VaadinIcon.CURLY_BRACKETS.create());
        button.setAriaLabel(LABEL_FORMAT_POLICY);
        button.setTooltipText(TOOLTIP_FORMAT_POLICY);
        button.addThemeVariants(ButtonVariant.LUMO_TERTIARY_INLINE, ButtonVariant.LUMO_SMALL);
        button.getStyle().set("transform", "scale(0.65)");
        button.getStyle().set("transform-origin", "left center");
        button.addClickListener(event -> editor.format());
        return button;
    }

    /*
     * Handles changes to variables document.
     */
    private void handleVariablesDocumentChanged(DocumentChangedEvent event) {
        if (hasInvalidDocumentSize(event.getNewValue(), LABEL_VARIABLES)) {
            return;
        }

        val validationResult = validator.validateVariablesJson(event.getNewValue());
        updateVariablesValidation(validationResult);

        if (validationResult.isValid()) {
            this.policyDecisionPoint.setVariables(parseVariablesFromJson(event.getNewValue()));
            updatePdpStatusDisplay();
        }
    }

    /*
     * Updates the variables validation display.
     */
    private void updateVariablesValidation(io.sapl.playground.domain.ValidationResult result) {
        if (result.isValid()) {
            variablesValidationDisplay.setIssues(List.of());
        } else {
            val issue = new Issue(result.message(), IssueSeverity.ERROR, null, null, null, null);
            variablesValidationDisplay.setIssues(List.of(issue));
        }
    }

    /*
     * Parses variables from JSON string.
     */
    private Map<String, Value> parseVariablesFromJson(String variablesJson) {
        try {
            val variablesObject = mapper.readTree(variablesJson);
            val variables       = HashMap.<String, Value>newHashMap(variablesObject.size());

            variablesObject.forEachEntry((name, value) -> {
                if (!PlaygroundValidator.isValidVariableName(name)) {
                    log.warn("Invalid variable name, skipping: {}", name);
                    return;
                }
                variables.put(name, ValueJsonMarshaller.fromJsonNode(value));
            });

            return variables;
        } catch (JacksonException exception) {
            log.error("Unexpected invalid JSON in variables after validation", exception);
            return Map.of();
        }
    }

    /*
     * Creates and adds a policy tab with the given document content. Parses the
     * policy name immediately to update the
     * tab title.
     */
    private Tab createAndAddPolicyTab(String policyDocument) {
        if (policyTabContexts.size() >= MAX_POLICY_TABS) {
            return null;
        }

        val components = createPolicyTabComponents(POLICY_NAME_PREFIX + policyTabCounter.getAndIncrement());

        leftTabSheet.add(components.tab, components.editorLayout);

        components.context.editor
                .addValidationFinishedListener(event -> handlePolicyValidation(components.context, event));
        components.context.editor.setDocument(policyDocument);

        val parsedDocument = DocumentCompiler.parseDocument(policyDocument);
        if (!parsedDocument.isInvalid()) {
            components.context.documentName = parsedDocument.name();
            components.context.titleLabel.setText(truncateTitle(parsedDocument.name()));
            components.context.statusIcon.setIcon(VaadinIcon.CHECK_CIRCLE);
            components.context.statusIcon.setColor(COLOR_GREEN);
        }

        return components.tab;
    }

    /*
     * Creates a new empty policy tab and selects it. Shows notification if maximum
     * tab limit is reached.
     */
    private void createNewPolicyTab() {
        val policyContent = String.format(DEFAULT_POLICY, newPolicyCounter.getAndIncrement());
        val tab           = createAndAddPolicyTab(policyContent);
        if (tab == null) {
            showNotification(MESSAGE_MAX_TABS_REACHED + MAX_POLICY_TABS + MESSAGE_REACHED_SUFFIX);
            return;
        }
        leftTabSheet.setSelectedTab(tab);
    }

    /*
     * Container for policy tab components.
     */
    private record PolicyTabComponents(Tab tab, PolicyTabContext context, VerticalLayout editorLayout) {}

    /*
     * Creates all components for a policy tab.
     */
    private PolicyTabComponents createPolicyTabComponents(String policyName) {
        val editor            = createSaplEditorLsp();
        val validationDisplay = new ValidationStatusDisplay();
        validationDisplay.setWidthFull();

        val editorLayout = new VerticalLayout();
        editorLayout.setSizeFull();
        editorLayout.setPadding(false);
        editorLayout.setSpacing(false);
        editorLayout.getStyle().set(CSS_PADDING, CSS_VALUE_SPACE_S);

        val formatButton = createFormatPolicyButton(editor);

        val controlsLayout = new HorizontalLayout();
        controlsLayout.setWidthFull();
        controlsLayout.setPadding(false);
        controlsLayout.setSpacing(true);
        controlsLayout.setAlignItems(FlexComponent.Alignment.CENTER);
        controlsLayout.getStyle().set(CSS_MARGIN_TOP, CSS_VALUE_SPACE_XS);
        controlsLayout.add(formatButton, validationDisplay);
        controlsLayout.setFlexGrow(1, validationDisplay);

        editor.setSizeFull();
        editor.getStyle().set(CSS_MIN_HEIGHT, CSS_VALUE_ZERO);
        editorLayout.add(editor, controlsLayout);
        editorLayout.setFlexGrow(1, editor);
        editorLayout.setFlexGrow(0, controlsLayout);

        val statusIcon = createIcon(VaadinIcon.QUESTION_CIRCLE, COLOR_ORANGE);
        statusIcon.setSize(CSS_VALUE_SIZE_0_875EM);
        statusIcon.getStyle().set(CSS_MARGIN_RIGHT, CSS_VALUE_SIZE_0_25EM);

        val titleLabel  = new Span(truncateTitle(policyName));
        val closeButton = createTabCloseButton();

        val tabContent = new HorizontalLayout(statusIcon, titleLabel, closeButton);
        tabContent.setSpacing(false);
        tabContent.setPadding(false);
        tabContent.getStyle().set(CSS_GAP, CSS_VALUE_SIZE_0_25EM);
        tabContent.setAlignItems(FlexComponent.Alignment.CENTER);

        val tab     = new Tab(tabContent);
        val context = new PolicyTabContext(editor, validationDisplay, statusIcon, titleLabel);

        policyTabContexts.put(tab, context);
        closeButton.addClickListener(event -> handlePolicyTabClose(tab));

        return new PolicyTabComponents(tab, context, editorLayout);
    }

    /*
     * Creates a SAPL policy editor.
     */
    private SaplEditorLsp createSaplEditorLsp() {
        val config = new SaplEditorLspConfiguration();
        config.setHasLineNumbers(true);
        config.setDarkTheme(isDarkMode);
        config.setWsUrl(permalinkConfiguration.getLspUrl());

        val editor = new SaplEditorLsp(config);
        editor.setConfigurationId(EDITOR_CONFIGURATION_ID);
        editor.setSizeFull();

        return editor;
    }

    /*
     * Creates a close button for policy tabs.
     */
    private Button createTabCloseButton() {
        val button = new Button(VaadinIcon.CLOSE_SMALL.create());
        button.addThemeVariants(ButtonVariant.LUMO_TERTIARY_INLINE, ButtonVariant.LUMO_SMALL);
        button.addClassName("tab-close");
        button.getStyle().set(CSS_MARGIN_LEFT, CSS_VALUE_SIZE_0_25EM);
        return button;
    }

    /*
     * Handles closing of a policy tab.
     */
    private void handlePolicyTabClose(Tab tab) {
        policyTabContexts.remove(tab);
        leftTabSheet.remove(tab);
        checkForPolicyNameCollisions();
        updatePolicyRetrievalPoint();
    }

    /*
     * Handles policy validation completion.
     */
    private void handlePolicyValidation(PolicyTabContext context, ValidationFinishedEvent event) {
        val document = context.editor.getDocument();

        if (hasInvalidDocumentSize(document, "Policy")) {
            val issue = new Issue(MESSAGE_DOCUMENT_TOO_LARGE, IssueSeverity.ERROR, null, null, null, null);
            context.validationDisplay.setIssues(List.of(issue));
            context.statusIcon.setIcon(VaadinIcon.CLOSE_CIRCLE);
            context.statusIcon.setColor(COLOR_RED);
            return;
        }

        val issues = event.getIssues();
        log.debug("handlePolicyValidation received {} issues", issues.length);
        for (var issue : issues) {
            log.debug("  Issue: {} (severity: {})", issue.getDescription(), issue.getSeverity());
        }
        val hasErrors      = PlaygroundValidator.hasErrorSeverityIssues(issues);
        val parsedDocument = DocumentCompiler.parseDocument(document);

        updatePolicyDocumentName(context, parsedDocument);
        updatePolicyValidationState(context, hasErrors, issues);
        checkForPolicyNameCollisions();
        updatePolicyRetrievalPoint();
    }

    /*
     * Collects all policy documents from tabs. Documents are returned in the same
     * order as tabs appear in the UI.
     */
    private List<String> collectAllPolicyDocuments() {
        val documents = new ArrayList<String>();

        for (var context : policyTabContexts.values()) {
            documents.add(context.editor.getDocument());
        }

        return documents;
    }

    /*
     * Updates the policy retrieval point with current policies. Collects all policy
     * documents from tabs and updates the
     * PDP's policy store. Called whenever policies change.
     */
    private void updatePolicyRetrievalPoint() {
        val documents = collectAllPolicyDocuments();
        this.policyDecisionPoint.updatePolicyRetrievalPoint(documents);
        updatePdpStatusDisplay();
    }

    /*
     * Updates the PDP status display based on the current PDP state from the
     * voter source. Shows state and error message when the configuration is
     * rejected.
     */
    private void updatePdpStatusDisplay() {
        val status = policyDecisionPoint.getPdpStatus();
        switch (status.state()) {
        case LOADED           -> pdpStatusDisplay.setIssues(List.of());
        case STALE            -> pdpStatusDisplay
                .setIssues(List.of(new Issue("PDP STALE - Using last valid configuration. " + status.lastError(),
                        IssueSeverity.WARNING, null, null, null, null)));
        case ERROR            -> pdpStatusDisplay.setIssues(
                List.of(new Issue("PDP ERROR - " + status.lastError(), IssueSeverity.ERROR, null, null, null, null)));
        case AWAITING_PLUGINS -> pdpStatusDisplay
                .setIssues(List.of(new Issue("PDP AWAITING_PLUGINS - Configuration retained until plugins arrive.",
                        IssueSeverity.WARNING, null, null, null, null)));
        }
    }

    /*
     * Updates policy document name in tab context.
     */
    private void updatePolicyDocumentName(PolicyTabContext context, Document parsedDocument) {
        if (!parsedDocument.isInvalid()) {
            context.documentName = parsedDocument.name();
        }
        context.titleLabel.setText(truncateTitle(context.documentName));
    }

    /*
     * Updates validation state display for policy and stores the validation state
     * in context for later restoration
     * after collision warnings.
     */
    private void updatePolicyValidationState(PolicyTabContext context, boolean hasErrors,
            io.sapl.vaadin.Issue[] issues) {
        log.debug("updatePolicyValidationState: hasErrors={}, issues={}", hasErrors, issues.length);
        context.lastValidationIssues = issues;
        context.lastHasErrors        = hasErrors;
        context.validationDisplay.setIssues(issues);
        if (hasErrors) {
            log.debug("Setting status icon to red error state");
            context.statusIcon.setIcon(VaadinIcon.CLOSE_CIRCLE);
            context.statusIcon.setColor(COLOR_RED);
        } else {
            log.debug("Setting status icon to green success state");
            context.statusIcon.setIcon(VaadinIcon.CHECK_CIRCLE);
            context.statusIcon.setColor(COLOR_GREEN);
        }
    }

    /*
     * Checks for and displays policy name collisions. Groups policies by document
     * name and identifies duplicates. For
     * tabs with collisions, shows a warning. For tabs without collisions, restores
     * their stored validation state from
     * the last Xtext/compile validation.
     */
    private void checkForPolicyNameCollisions() {
        val documentNamesToTabs = groupTabsByDocumentName();
        val duplicateNames      = findDuplicateDocumentNames(documentNamesToTabs);

        for (var entry : policyTabContexts.entrySet()) {
            val context = entry.getValue();
            if (duplicateNames.contains(context.documentName)) {
                setCollisionWarningState(context);
            } else {
                restoreStoredValidationState(context);
            }
        }
    }

    /*
     * Groups tabs by their document names.
     */
    private Map<String, List<Tab>> groupTabsByDocumentName() {
        val nameToTabs = new HashMap<String, List<Tab>>();

        for (var entry : policyTabContexts.entrySet()) {
            val tab     = entry.getKey();
            val context = entry.getValue();
            if (!POLICY_NAME_UNKNOWN.equals(context.documentName)) {
                nameToTabs.computeIfAbsent(context.documentName, k -> new ArrayList<>()).add(tab);
            }
        }

        return nameToTabs;
    }

    /*
     * Finds duplicate document names.
     */
    private Set<String> findDuplicateDocumentNames(Map<String, List<Tab>> documentNamesToTabs) {
        return documentNamesToTabs.entrySet().stream().filter(entry -> entry.getValue().size() > 1)
                .map(Map.Entry::getKey).collect(Collectors.toSet());
    }

    /*
     * Sets collision warning state on tab context.
     */
    private void setCollisionWarningState(PolicyTabContext context) {
        context.statusIcon.setIcon(VaadinIcon.WARNING);
        context.statusIcon.setColor(COLOR_ORANGE);
        val warningMessage = MESSAGE_NAME_COLLISION_PREFIX + context.documentName + MESSAGE_NAME_COLLISION_SUFFIX;
        val issue          = new Issue(warningMessage, IssueSeverity.WARNING, null, null, null, null);
        context.validationDisplay.setIssues(List.of(issue));
    }

    /*
     * Restores the stored validation state after collision cleared. Uses the
     * validation issues saved from the last
     * Xtext/compile validation.
     */
    private void restoreStoredValidationState(PolicyTabContext context) {
        context.validationDisplay.setIssues(context.lastValidationIssues);
        if (context.lastHasErrors) {
            context.statusIcon.setIcon(VaadinIcon.CLOSE_CIRCLE);
            context.statusIcon.setColor(COLOR_RED);
        } else {
            context.statusIcon.setIcon(VaadinIcon.CHECK_CIRCLE);
            context.statusIcon.setColor(COLOR_GREEN);
        }
    }

    /*
     * Truncates title text to maximum length.
     */
    private String truncateTitle(String title) {
        if (title == null) {
            return "";
        }
        if (title.length() <= MAX_TITLE_LENGTH) {
            return title;
        }
        return title.substring(0, MAX_TITLE_LENGTH) + "...";
    }

    /*
     * Builds the application header.
     */
    private HorizontalLayout buildHeader() {
        val header = new HorizontalLayout();
        header.setWidthFull();
        header.setPadding(false);
        header.setSpacing(true);
        header.setAlignItems(FlexComponent.Alignment.CENTER);
        header.getStyle().set(CSS_BACKGROUND_COLOR, CSS_VALUE_CONTRAST_5PCT).set(CSS_PADDING, "0.15rem 0.75rem");

        val logoDark = new Image("sapl-icon-dark.svg", LABEL_SAPL_LOGO);
        logoDark.setHeight("2rem");
        logoDark.setClassName("logo-dark");

        val logoLight = new Image("sapl-icon-light.svg", LABEL_SAPL_LOGO);
        logoLight.setHeight("2rem");
        logoLight.setClassName("logo-light");

        val logoTitle = new Span("SAPL");
        logoTitle.getStyle().set(CSS_FONT_SIZE, "1.1rem").set(CSS_FONT_WEIGHT, "800").set("letter-spacing", "-0.03em")
                .set("line-height", "1");

        val logoSubtitle = new Span("Playground " + SaplBuildInfo.version().replace("-SNAPSHOT", ""));
        logoSubtitle.getStyle().set(CSS_FONT_SIZE, "0.55rem").set(CSS_FONT_WEIGHT, "500")
                .set(CSS_COLOR, "var(--vaadin-text-color-secondary)").set("letter-spacing", "0.04em")
                .set(CSS_MARGIN_TOP, "-2px").set(CSS_WHITE_SPACE, "nowrap");

        val logoText = new Div(logoTitle, logoSubtitle);
        logoText.getStyle().set("display", "flex").set("flex-direction", "column").set(CSS_GAP, "0");

        val logoGroup = new HorizontalLayout(logoDark, logoLight, logoText);
        logoGroup.setAlignItems(FlexComponent.Alignment.CENTER);
        logoGroup.setSpacing(false);
        logoGroup.getStyle().set(CSS_GAP, CSS_VALUE_SPACE_S);

        val combiningAlgorithmLayout = createCombiningAlgorithmLayout();
        val examplesMenu             = createExamplesMenu();
        val shareButton              = createShareButton();
        val homepageLink             = createHomepageLink();

        val leftSection = new HorizontalLayout(logoGroup, examplesMenu, combiningAlgorithmLayout);
        leftSection.setAlignItems(FlexComponent.Alignment.CENTER);
        leftSection.setSpacing(true);

        val spacer = new Span();
        spacer.getStyle().set(CSS_FLEX_GROW, CSS_VALUE_ONE);

        themeToggle = new ThemeToggleButton();
        themeToggle.addThemeToggleListener(event -> applyColorScheme(event.isDarkMode()));

        val rightSection = new HorizontalLayout(homepageLink, shareButton, themeToggle);
        rightSection.setAlignItems(FlexComponent.Alignment.CENTER);
        rightSection.setSpacing(true);

        header.add(leftSection, spacer, rightSection);

        return header;
    }

    /*
     * Creates homepage link button.
     */
    private Button createHomepageLink() {
        val button = new Button(LABEL_SAPL_HOMEPAGE, VaadinIcon.EXTERNAL_LINK.create());
        button.addThemeVariants(ButtonVariant.LUMO_TERTIARY);
        button.addClickListener(event -> getUI().ifPresent(ui -> ui.getPage().open(URL_SAPL_HOMEPAGE, TARGET_BLANK)));
        return button;
    }

    /*
     * Creates share button for generating permalinks.
     */
    private Button createShareButton() {
        val button = new Button(LABEL_SHARE, VaadinIcon.LINK.create());
        button.addThemeVariants(ButtonVariant.LUMO_TERTIARY);
        button.setTooltipText(TOOLTIP_CREATE_SHAREABLE_LINK);
        button.addClickListener(event -> handleShareButtonClick());
        return button;
    }

    /*
     * Detects the host page color scheme on attach and keeps the editors in sync
     * with it. The application shell follows prefers-color-scheme automatically via
     * the LIGHT_DARK color scheme, but the CodeMirror editors are separate web
     * components whose theme is only driven from the server, so they must be
     * aligned explicitly on the initial load and whenever the preference changes.
     */
    private void detectHostColorScheme(AttachEvent attachEvent) {
        attachEvent.getUI().getPage().executeJs(JS_DETECT_COLOR_SCHEME, getElement());
        getElement()
                .addEventListener("host-theme",
                        event -> applyColorScheme(event.getEventData().get("event.detail.dark").booleanValue()))
                .addEventData("event.detail.dark");
    }

    private void applyColorScheme(boolean darkMode) {
        isDarkMode = darkMode;
        if (themeToggle != null)
            themeToggle.setDarkMode(isDarkMode);

        val scheme = isDarkMode ? ColorScheme.Value.DARK : ColorScheme.Value.LIGHT;
        getUI().ifPresent(ui -> ui.getPage().setColorScheme(scheme));

        policyTabContexts.values().forEach(ctx -> ctx.editor.setDarkTheme(isDarkMode));
        if (subscriptionEditor != null)
            subscriptionEditor.setDarkTheme(isDarkMode);
        if (variablesEditor != null)
            variablesEditor.setDarkTheme(isDarkMode);
        if (decisionJsonEditor != null)
            decisionJsonEditor.setDarkTheme(isDarkMode);
        if (decisionJsonReportEditor != null)
            decisionJsonReportEditor.setDarkTheme(isDarkMode);
        if (decisionJsonTraceEditor != null)
            decisionJsonTraceEditor.setDarkTheme(isDarkMode);
        if (traceGraphVisualization != null)
            traceGraphVisualization.setDarkTheme(isDarkMode);
    }

    /*
     * Handles share button click by creating and displaying permalink.
     */
    private void handleShareButtonClick() {
        try {
            val state        = collectCurrentPlaygroundState();
            val encoded      = permalinkService.encode(state);
            val permalinkUrl = buildPermalinkUrl(encoded);
            showShareDialog(permalinkUrl);
        } catch (PermalinkService.PermalinkException exception) {
            log.error("Failed to create permalink", exception);
            showNotification(MESSAGE_FAILED_CREATE_PERMALINK + exception.getMessage());
        }
    }

    /*
     * Collects current playground state from all editors.
     */
    private PermalinkService.PlaygroundState collectCurrentPlaygroundState() {
        val policies            = collectAllPolicyDocuments();
        val subscription        = subscriptionEditor.getDocument();
        val variables           = variablesEditor.getDocument();
        val combiningAlgorithm  = getCurrentCombiningAlgorithm();
        val selectedPolicyIndex = getSelectedPolicyIndex();

        return new PermalinkService.PlaygroundState(policies, subscription, variables, combiningAlgorithm,
                selectedPolicyIndex);
    }

    /*
     * Gets the index of the currently selected policy tab. Returns null if
     * variables tab is selected or no tab is
     * selected.
     */
    private Integer getSelectedPolicyIndex() {
        val selectedTab = leftTabSheet.getSelectedTab();
        if (selectedTab == null || selectedTab == variablesTab) {
            return null;
        }

        var index = 0;
        for (var tab : policyTabContexts.keySet()) {
            if (tab.equals(selectedTab)) {
                return index;
            }
            index++;
        }

        return null;
    }

    /*
     * Builds full permalink URL from encoded state.
     */
    private String buildPermalinkUrl(String encoded) {
        return permalinkConfiguration.getBaseUrl() + URL_HASH_PREFIX + encoded;
    }

    /*
     * Shows dialog with permalink URL and copy functionality.
     */
    private void showShareDialog(String permalinkUrl) {
        val dialog = new Dialog();
        dialog.setHeaderTitle(LABEL_SHARE_PLAYGROUND_STATE);

        val layout = new VerticalLayout();
        layout.setPadding(true);
        layout.setSpacing(true);
        layout.setWidth(CSS_VALUE_SIZE_600PX);

        val explanation = new Paragraph(MESSAGE_SHARE_EXPLANATION);

        val urlField = new TextField();
        urlField.setValue(permalinkUrl);
        urlField.setWidthFull();
        urlField.setReadOnly(true);

        val copyButton = new Button(LABEL_COPY_TO_CLIPBOARD, VaadinIcon.CLIPBOARD.create());
        copyButton.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
        copyButton.addClickListener(event -> {
            copyToClipboard(permalinkUrl);
            dialog.close();
        });

        val closeButton = new Button(LABEL_CLOSE, event -> dialog.close());

        val buttonLayout = new HorizontalLayout(copyButton, closeButton);
        buttonLayout.setJustifyContentMode(FlexComponent.JustifyContentMode.END);
        buttonLayout.setWidthFull();

        layout.add(explanation, urlField, buttonLayout);
        dialog.add(layout);
        dialog.open();
    }

    private static final List<VotingMode> VOTING_MODES = List.of(VotingMode.PRIORITY_DENY, VotingMode.PRIORITY_PERMIT,
            VotingMode.UNANIMOUS, VotingMode.UNANIMOUS_STRICT, VotingMode.UNIQUE);

    /*
     * Creates combining algorithm selection layout with 3 comboboxes.
     */
    private HorizontalLayout createCombiningAlgorithmLayout() {
        votingModeComboBox = new ComboBox<>();
        votingModeComboBox.setItems(VOTING_MODES);
        votingModeComboBox.setItemLabelGenerator(PlaygroundView::formatVotingMode);
        votingModeComboBox.setValue(VotingMode.PRIORITY_DENY);
        votingModeComboBox.addValueChangeListener(event -> handleAlgorithmComponentChange());

        defaultDecisionComboBox = new ComboBox<>();
        defaultDecisionComboBox.setItems(DefaultDecision.values());
        defaultDecisionComboBox.setItemLabelGenerator(PlaygroundView::formatDefaultDecision);
        defaultDecisionComboBox.setValue(DefaultDecision.ABSTAIN);
        defaultDecisionComboBox.addValueChangeListener(event -> handleAlgorithmComponentChange());

        errorHandlingComboBox = new ComboBox<>();
        errorHandlingComboBox.setItems(ErrorHandling.values());
        errorHandlingComboBox.setItemLabelGenerator(PlaygroundView::formatErrorHandling);
        errorHandlingComboBox.setValue(ErrorHandling.PROPAGATE);
        errorHandlingComboBox.addValueChangeListener(event -> handleAlgorithmComponentChange());

        val algorithmLabel = new Span(LABEL_COMBINING_ALGORITHM);
        val orLabel        = new Span(LABEL_OR);
        val errorsLabel    = new Span(LABEL_ERRORS_SEPARATOR);

        val layout = new HorizontalLayout(algorithmLabel, votingModeComboBox, orLabel, defaultDecisionComboBox,
                errorsLabel, errorHandlingComboBox);
        layout.setAlignItems(FlexComponent.Alignment.CENTER);
        layout.setSpacing(true);
        layout.getStyle().set("background", CSS_VALUE_CONTRAST_5PCT).set("border-radius", CSS_VALUE_SPACE_S)
                .set(CSS_PADDING, CSS_VALUE_SPACE_S);

        return layout;
    }

    private static String formatVotingMode(VotingMode mode) {
        return mode.name().replace('_', ' ').toLowerCase();
    }

    private static String formatDefaultDecision(DefaultDecision decision) {
        return decision.name().toLowerCase();
    }

    private static String formatErrorHandling(ErrorHandling handling) {
        return handling.name().toLowerCase();
    }

    /*
     * Creates examples menu with categorized examples.
     */
    private Button createExamplesMenu() {
        val button = new Button(LABEL_EXAMPLES, VaadinIcon.CHEVRON_DOWN_SMALL.create());
        button.addThemeVariants(ButtonVariant.LUMO_TERTIARY);
        button.setIconAfterText(true);
        val contextMenu = new ContextMenu(button);
        contextMenu.setOpenOnClick(true);
        for (val category : ExamplesCollection.getAllCategories()) {
            val categoryIcon = VaadinIcon.valueOf(category.iconName()).create();
            categoryIcon.setSize(CSS_VALUE_ONE_EM);
            val categoryLabel = new Span(categoryIcon, new Text(" " + category.name()));
            val categoryItem  = contextMenu.addItem(categoryLabel);
            val categoryMenu  = categoryItem.getSubMenu();
            for (val example : category.examples()) {
                categoryMenu.addItem(example.displayName(), event -> loadExampleWithConfirmation(example));
            }
        }
        return button;
    }

    /*
     * Checks for URL fragment on initial page load. Handles both example and
     * permalink fragments.
     */
    private void checkInitialFragment() {
        getUI().ifPresent(ui -> ui.getPage().executeJs(JS_GET_URL_FRAGMENT).then(String.class, this::processFragment));
    }

    /*
     * Sets up JavaScript listener for hash changes in the browser. Allows handling
     * of URL changes while the view is
     * already open.
     */
    private void setupHashChangeListener() {
        getUI().ifPresent(ui -> ui.getPage().executeJs(JS_SETUP_HASH_LISTENER, getElement()));
    }

    /*
     * Removes JavaScript listener for hash changes. Called during cleanup to
     * prevent memory leaks.
     */
    private void cleanupHashChangeListener() {
        getUI().ifPresent(ui -> ui.getPage().executeJs(JS_CLEANUP_HASH_LISTENER));
    }

    /**
     * Handles hash change events from the browser. Called via JavaScript when the
     * URL fragment changes. Validates input
     * to prevent XSS injection attacks. Modern browsers support hash fragments up
     * to 64KB safely.
     */
    @ClientCallable
    public void handleHashChange(String fragment) {
        if (!isValidFragment(fragment)) {
            return;
        }

        processFragment(fragment);
    }

    /*
     * Validates a URL fragment for security and length constraints. Checks for
     * null, empty, excessive length, and
     * invalid characters.
     */
    private boolean isValidFragment(String fragment) {
        if (fragment == null || fragment.isEmpty()) {
            return false;
        }

        if (fragment.length() > MAX_FRAGMENT_LENGTH) {
            log.warn("Fragment exceeds maximum length: {}", fragment.length());
            return false;
        }

        if (!fragment.matches("^[a-zA-Z0-9/_-]*$")) {
            log.warn("Fragment contains invalid characters");
            return false;
        }

        return true;
    }

    /*
     * Processes URL fragment and loads appropriate state.
     */
    private void processFragment(String fragment) {
        if (fragment != null && !fragment.isEmpty()) {
            if (fragment.startsWith(FRAGMENT_PREFIX_EXAMPLE)) {
                val slug = fragment.substring(EXAMPLE_PREFIX_LENGTH);
                loadExampleBySlugWithoutConfirmation(slug);
            } else if (fragment.startsWith(FRAGMENT_PREFIX_PERMALINK)) {
                val encoded = fragment.substring(PERMALINK_PREFIX_LENGTH);
                loadPermalinkState(encoded);
            }
        }
    }

    /*
     * Loads playground state from encoded permalink string.
     */
    private void loadPermalinkState(String encoded) {
        try {
            val state = permalinkService.decode(encoded);
            loadPlaygroundState(state);
        } catch (PermalinkService.PermalinkException exception) {
            log.error("Failed to load permalink", exception);
            showNotification(MESSAGE_FAILED_LOAD_PERMALINK);
            initializeDefaultValues();
        }
    }

    /*
     * Loads playground state into editors.
     */
    private void loadPlaygroundState(PermalinkService.PlaygroundState state) {
        stopSubscription();
        clearDecisionBuffer();
        removeAllPolicyTabs();

        val createdTabs = new ArrayList<Tab>();
        for (val policy : state.policies()) {
            val tab = createAndAddPolicyTab(policy);
            if (tab == null) {
                showNotification(MESSAGE_STATE_TOO_MANY_POLICIES + MAX_POLICY_TABS);
                break;
            }
            createdTabs.add(tab);
        }

        selectAppropriateTab(createdTabs, state.selectedPolicyIndex());

        setCombiningAlgorithmQuietly(state.combiningAlgorithm());
        variablesEditor.setDocument(state.variables());
        subscriptionEditor.setDocument(state.subscription());
        updatePolicyRetrievalPoint();
    }

    /*
     * Selects the appropriate tab after loading state. Prefers the previously
     * selected policy tab, falls back to first
     * policy tab.
     */
    private void selectAppropriateTab(List<Tab> createdTabs, Integer selectedPolicyIndex) {
        if (createdTabs.isEmpty()) {
            return;
        }

        Tab tabToSelect;
        if (selectedPolicyIndex != null && selectedPolicyIndex >= 0 && selectedPolicyIndex < createdTabs.size()) {
            tabToSelect = createdTabs.get(selectedPolicyIndex);
        } else {
            tabToSelect = createdTabs.getFirst();
        }

        leftTabSheet.setSelectedTab(tabToSelect);
    }

    /*
     * Loads example with user confirmation.
     */
    private void loadExampleWithConfirmation(Example example) {
        val dialog = new ConfirmDialog();
        dialog.setHeader(LABEL_LOAD_EXAMPLE + ": " + example.displayName());
        dialog.setText(example.description() + "\n\n" + MESSAGE_EXAMPLE_LOAD_CONFIRMATION);

        dialog.setCancelable(true);
        dialog.setConfirmText(LABEL_LOAD_EXAMPLE);
        dialog.addConfirmListener(event -> {
            loadExample(example);
            updateUrlFragment(example.slug());
        });

        dialog.open();
    }

    /*
     * Loads example by slug without confirmation.
     */
    private void loadExampleBySlugWithoutConfirmation(String slug) {
        ExamplesCollection.findBySlug(slug).ifPresent(this::loadExample);
    }

    /*
     * Loads an example into the playground. Stops active subscription, clears
     * state, loads example content, and updates
     * PDP.
     */
    private void loadExample(Example example) {
        stopSubscription();
        clearDecisionBuffer();
        removeAllPolicyTabs();

        val createdTabs = new ArrayList<Tab>();
        for (val policy : example.policies()) {
            val tab = createAndAddPolicyTab(policy);
            if (tab == null) {
                showNotification(MESSAGE_EXAMPLE_TOO_MANY_POLICIES + MAX_POLICY_TABS);
                break;
            }
            createdTabs.add(tab);
        }

        if (!createdTabs.isEmpty()) {
            leftTabSheet.setSelectedTab(createdTabs.getFirst());
        }

        setCombiningAlgorithmQuietly(example.combiningAlgorithm());
        variablesEditor.setDocument(example.variables());
        subscriptionEditor.setDocument(example.subscription());
        updatePolicyRetrievalPoint();
    }

    /*
     * Removes all policy tabs from the tab sheet.
     */
    private void removeAllPolicyTabs() {
        val tabsToRemove = policyTabContexts.keySet().stream().toList();
        for (val tab : tabsToRemove) {
            policyTabContexts.remove(tab);
            leftTabSheet.remove(tab);
        }
    }

    /*
     * Sets combining algorithm without triggering change event.
     */
    private void setCombiningAlgorithmQuietly(CombiningAlgorithm algorithm) {
        if (votingModeComboBox != null && defaultDecisionComboBox != null && errorHandlingComboBox != null) {
            votingModeComboBox.setValue(algorithm.votingMode());
            defaultDecisionComboBox.setValue(algorithm.defaultDecision());
            errorHandlingComboBox.setValue(algorithm.errorHandling());
            policyDecisionPoint.setCombiningAlgorithm(algorithm);
            updatePdpStatusDisplay();
        }
    }

    /*
     * Gets the current combining algorithm from the 3 comboboxes.
     */
    private CombiningAlgorithm getCurrentCombiningAlgorithm() {
        return new CombiningAlgorithm(votingModeComboBox.getValue(), defaultDecisionComboBox.getValue(),
                errorHandlingComboBox.getValue());
    }

    /*
     * Updates the URL fragment for sharing.
     */
    private void updateUrlFragment(String slug) {
        getUI().ifPresent(ui -> ui.getPage().executeJs(JS_SET_FRAGMENT_EXAMPLE, slug));
    }

    /*
     * Handles change in any combining algorithm component.
     */
    private void handleAlgorithmComponentChange() {
        this.policyDecisionPoint.setCombiningAlgorithm(getCurrentCombiningAlgorithm());
        updatePdpStatusDisplay();
    }

    /*
     * Creates read-only JSON editor.
     */
    private JsonEditor createReadOnlyJsonEditorLsp() {
        val editor = createJsonEditorLsp(false);
        editor.getElement().getStyle().set(CSS_WIDTH, CSS_VALUE_SIZE_100PCT);
        return editor;
    }

    /*
     * Creates JSON editor with specified configuration.
     */
    private JsonEditor createJsonEditorLsp(boolean hasLineNumbers) {
        val config = new JsonEditorConfiguration();
        config.setHasLineNumbers(hasLineNumbers);
        config.setDarkTheme(isDarkMode);
        config.setReadOnly(!hasLineNumbers);
        config.setLint(hasLineNumbers);
        return new JsonEditor(config);
    }

    /*
     * Creates icon with specified type and color.
     */
    private Icon createIcon(IconFactory iconType, String color) {
        val icon = iconType.create();
        icon.setColor(color);
        return icon;
    }
}
