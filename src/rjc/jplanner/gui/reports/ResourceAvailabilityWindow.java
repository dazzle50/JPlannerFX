/**************************************************************************
 *  Copyright (C) 2026 by Richard Crook                                   *
 *  https://github.com/dazzle50/JPlannerFX                                *
 *                                                                        *
 *  This program is free software: you can redistribute it and/or modify  *
 *  it under the terms of the GNU General Public License as published by  *
 *  the Free Software Foundation, either version 3 of the License, or     *
 *  (at your option) any later version.                                   *
 *                                                                        *
 *  This program is distributed in the hope that it will be useful,       *
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of        *
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the         *
 *  GNU General Public License for more details.                          *
 *                                                                        *
 *  You should have received a copy of the GNU General Public License     *
 *  along with this program.  If not, see http://www.gnu.org/licenses/    *
 **************************************************************************/

package rjc.jplanner.gui.reports;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import javafx.animation.PauseTransition;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Group;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.stage.WindowEvent;
import javafx.util.Duration;
import rjc.jplanner.Main;
import rjc.jplanner.gui.CollapseBox;
import rjc.jplanner.gui.TimeSpanField;
import rjc.jplanner.plan.Plan;
import rjc.jplanner.plan.Plan.ScheduleOutcome;
import rjc.jplanner.plan.TimeSpan;
import rjc.jplanner.plan.resources.Resource;
import rjc.jplanner.plan.schedule.ResourceAvailability;
import rjc.jplanner.plan.schedule.ResourceAvailability.Shift;
import rjc.jplanner.plan.schedule.ResourceAvailability.Slot;
import rjc.jplanner.plan.tasks.Task;
import rjc.jplanner.plan.tasks.TaskResources;
import rjc.table.control.DateField;
import rjc.table.data.types.Date;
import rjc.table.data.types.DateTime;
import rjc.table.view.TableView;
import rjc.table.view.axis.TableAxis;
import rjc.table.view.cell.CellDrawer;

/*************************************************************************************************/
/***************** Window for finding spare capacity in the retained schedule ********************/
/*************************************************************************************************/

public final class ResourceAvailabilityWindow extends Stage
{
  private static final int PAGE_SIZE   = 2500; // summary rows on one page
  private static final int SHIFT_BATCH = 50;   // working periods to reveal at a time

  // resource identity and the text used in the resource picker
  private record ResourceChoice( Resource resource, String label )
  {
    /****************************************** toString *****************************************/
    @Override
    public String toString()
    {
      // show the display label in the picker
      return label;
    }
  }

  // validated filter values for the current results
  private record Filters( ResourceChoice resource, Date from, Date through, BigDecimal spare, TimeSpan workingTime )
  {
  }

  // date picker with an optional date bound
  private static final class OptionalDateField extends DateField
  {
    /**************************************** constructor ****************************************/
    OptionalDateField()
    {
      // start without a date bound and retain the existing calendar picker
      setStatus( ReportTable.createStatus() );
      setText( "" );
      setPrefWidth( 145 );
    }

    /******************************************* setDate ******************************************/
    @Override
    public void setDate( Date date )
    {
      // selecting the last date again must fill the field after its text was cleared
      boolean sameDate = date.equals( getDate() );
      super.setDate( date );
      if ( sameDate )
        setText( date.toString() );
    }

    /****************************************** parseText ****************************************/
    @Override
    protected void parseText( String text )
    {
      // accept blank dates without changing the last date used by the picker
      if ( !text.isBlank() )
        super.parseText( text );
    }

    /****************************************** validText ****************************************/
    @Override
    protected void validText()
    {
      // keep blank and invalid text as entered so focus changes do not alter the requested range
      if ( !getText().isBlank() )
        try
        {
          Date.parse( getText().strip() );
          super.validText();
        }
        catch ( DateTimeException | ArithmeticException | IllegalArgumentException invalid )
        {
          // leave the report's validation message and the entered text visible
        }
    }
  }

  private final Plan                     m_plan;                                                         // plan displayed by this window
  private final ResourceAvailabilityData m_data;                                                         // rows shown on the current page
  private final TableView                m_table;                                                        // existing JTableFX table
  private final OptionalDateField        m_from        = new OptionalDateField();                        // inclusive lower date, blank for no bound
  private final OptionalDateField        m_through     = new OptionalDateField();                        // inclusive upper date, blank for no bound
  private final ComboBox<ResourceChoice> m_resource    = new ComboBox<>();                               // selected resource or all named resources
  private final TextField                m_spare       = new TextField( "0.00" );                        // minimum spare capacity per row
  private final TimeSpanField            m_workingTime = new TimeSpanField();                            // minimum working time per finite row
  private final Label                    m_status      = new Label();                                    // schedule or validation status
  private final Label                    m_pageLabel   = new Label();                                    // current page number
  private final Button                   m_previous    = new Button( "Previous" );                       // display the preceding page
  private final Button                   m_next        = new Button( "Next" );                           // display the following page
  private final HBox                     m_paging      = new HBox( 8, m_previous, m_pageLabel, m_next ); // controls for multi-page results
  private final PauseTransition          m_filterDelay = new PauseTransition( Duration.millis( 180 ) );  // wait for typing
  private final List<List<Slot>>         m_pages       = new ArrayList<>();                              // pages already visited under these filters
  private final List<Shift>              m_shifts      = new ArrayList<>();                              // working periods shown for the expanded row

  private Slot                           m_expanded;                                                     // summary row currently expanded
  private Iterator<Shift>                m_shiftCursor;                                                  // undisplayed working periods

  private boolean                        m_refreshingResources;                                          // suppress selection changes while refreshing the
                                                                                                         // picker
  private ResourceAvailability           m_results;                                                      // calculation positioned at the next unread row
  private Filters                        m_filters;                                                      // filters used to calculate the current results
  private Slot                           m_pending;                                                      // first unread row, or null when the result is
                                                                                                         // exhausted
  private int                            m_page;                                                         // index of the displayed page

  /***************************************** constructor *****************************************/
  public ResourceAvailabilityWindow( Plan plan )
  {
    // build an independent report with date, resource and working-time filters
    m_plan = plan;
    m_data = new ResourceAvailabilityData( plan );
    m_table = createTable();
    setTitle( "Resource Availability" );
    if ( Main.getIcon() != null )
      getIcons().add( Main.getIcon() );

    m_spare.setPrefColumnCount( 7 );
    m_workingTime.setPrefWidth( 120 );
    m_workingTime.setValue( new TimeSpan( "0H" ) );
    m_workingTime.setTooltip( new Tooltip(
        "Minimum total across the working periods in a row. " + "Use H for hours, M for minutes or S for seconds." ) );
    m_from.setTooltip( new Tooltip(
        "Enter a From date to bound availability at the start. " + "Open starts and their working time are blank." ) );
    m_through.setTooltip( new Tooltip(
        "Enter a Through date to bound availability at the end. " + "Open ends and their working time are blank." ) );
    var dates = new HBox( 8, label( "From", m_from ), m_from, label( "Through", m_through ), m_through,
        label( "Resource", m_resource ), m_resource );
    var limits = new HBox( 8, label( "Minimum spare quantity", m_spare ), m_spare,
        label( "Minimum working time", m_workingTime ), m_workingTime );
    dates.setAlignment( Pos.CENTER_LEFT );
    limits.setAlignment( Pos.CENTER_LEFT );
    var filters = new VBox( 8, dates, limits );
    filters.setPadding( new Insets( 8 ) );

    m_status.setWrapText( true );
    var spacer = new Region();
    HBox.setHgrow( spacer, Priority.ALWAYS );
    m_paging.setAlignment( Pos.CENTER_LEFT );
    m_paging.managedProperty().bind( m_paging.visibleProperty() );
    var footer = new HBox( 8, m_status, spacer, m_paging );
    footer.setPadding( new Insets( 8 ) );
    footer.setAlignment( Pos.CENTER_LEFT );
    // attach the scene first because the date pickers track their window's position
    var scene = new Scene( new Group(), 1110, 530 );
    setScene( scene );
    scene.setRoot( new BorderPane( m_table, filters, null, footer, null ) );

    // date and quantity text can be temporarily incomplete while typing
    m_filterDelay.setOnFinished( _ -> search() );
    for ( TextField field : List.of( m_from, m_through, m_spare, m_workingTime ) )
    {
      field.textProperty().addListener( ( _, _, _ ) -> m_filterDelay.playFromStart() );
      field.setOnAction( _ -> search() );
    }
    m_resource.valueProperty().addListener( ( _, _, _ ) ->
    {
      if ( !m_refreshingResources )
        search();
    } );
    m_previous.setOnAction( _ -> showPage( m_page - 1 ) );
    m_next.setOnAction( _ -> showPage( m_page + 1 ) );
    addEventHandler( WindowEvent.WINDOW_HIDDEN, _ -> m_filterDelay.stop() );
    refresh();
  }

  /******************************************** label ********************************************/
  private static Label label( String text, Node control )
  {
    // associate each visible label with its input
    var label = new Label( text );
    label.setLabelFor( control );
    return label;
  }

  /***************************************** createTable *****************************************/
  private TableView createTable()
  {
    // show summaries and their expandable working periods in the existing report table
    var table = new TableView( m_data, "Resource Availability" )
    {
      @Override
      public CellDrawer getCellDrawer()
      {
        // format date boundaries and resource quantities for the report
        return new CellDrawer()
        {
          @Override
          protected Pos getTextAlignment()
          {
            // align resource labels to the left and resource quantities to the right
            if ( dataColumn == 0 )
              return Pos.CENTER_LEFT;
            return value instanceof BigDecimal ? Pos.CENTER_RIGHT : super.getTextAlignment();
          }

          @Override
          protected void drawContent()
          {
            // draw the resource name and its box within the visible part of the cell
            var row = dataColumn == 0 ? m_data.row( dataRow ) : null;
            if ( row == null || row.slot() == null )
            {
              super.drawContent();
              return;
            }

            var insets = getZoomTextInsets();
            if ( w - insets.getLeft() - insets.getRight() >= 1.0 )
              super.drawContent();

            if ( row.slot().hasGaps() )
            {
              var box = CollapseBox.getBounds( this, view.getZoom().get() );
              if ( box != null )
                CollapseBox.draw( gc, box, row.slot() != m_expanded );
            }
          }

          @Override
          protected String getText()
          {
            // show precise boundaries and preserve fractional capacity
            if ( value instanceof DateTime date )
              return ReportTable.formatDate( m_plan, date );
            if ( value instanceof BigDecimal quantity )
            {
              quantity = quantity.stripTrailingZeros();
              return quantity.setScale( Math.max( 2, quantity.scale() ) ).toPlainString();
            }
            return super.getText();
          }
        };
      }
    };

    // keep each summary and its detail together when the visible page is rebuilt
    ReportTable.configure( table );
    int[] widths = { 180, 215, 215, 115, 102, 102, 102 };
    for ( int column = 0; column < widths.length; column++ )
      table.getColumnsAxis().setNominalSize( column, widths[column] );

    table.addEventHandler( MouseEvent.MOUSE_CLICKED, this::detailClicked );
    table.addEventFilter( KeyEvent.KEY_PRESSED, this::detailKeyPressed );
    return table;
  }

  /***************************************** detailClicked ***************************************/
  private void detailClicked( MouseEvent event )
  {
    // toggle the summary only when its control is clicked, or activate the show-more row
    if ( event.getButton() != MouseButton.PRIMARY || event.getClickCount() != 1 )
      return;

    var point = m_table.sceneToLocal( event.getSceneX(), event.getSceneY() );
    // a partially visible cell can extend beyond the canvas into a scrollbar
    if ( point.getX() < m_table.getHeaderWidth() || point.getY() < m_table.getHeaderHeight()
        || point.getX() >= m_table.getCanvas().getWidth() || point.getY() >= m_table.getCanvas().getHeight() )
      return;

    int column = m_table.getColumnIndex( (int) point.getX() );
    int row = m_table.getRowIndex( (int) point.getY() );
    if ( !isResourceCell( column, row ) )
      return;

    var cell = m_table.getCellDrawer();
    cell.setIndex( m_table, column, row );
    double x = point.getX() - cell.x;
    if ( x < 0 || x >= cell.w || point.getY() < cell.y || point.getY() >= cell.y + cell.h )
      return;

    // resolve the row from the clicked cell without relying on the renderer's cached data
    int dataRow = cell.getDataRow();
    var detail = m_data.row( dataRow );
    if ( detail == null )
      return;

    // use the drawn box bounds for expandable summaries
    if ( detail.slot() != null )
    {
      if ( !detail.slot().hasGaps() )
        return;
      cell.getValueVisual();
      var box = CollapseBox.getBounds( cell, m_table.getZoom().get() );
      if ( box == null || !box.contains( point ) )
        return;
    }

    if ( activateDetail( column, dataRow ) )
      event.consume();
  }

  /*************************************** detailKeyPressed **************************************/
  private void detailKeyPressed( KeyEvent event )
  {
    // let Space or Enter activate the focused resource cell
    if ( event.getCode() != KeyCode.SPACE && event.getCode() != KeyCode.ENTER )
      return;

    var focus = m_table.getFocusCell();
    if ( isResourceCell( focus.getColumn(), focus.getRow() )
        && activateDetail( focus.getColumn(), m_table.getRowsAxis().getDataIndex( focus.getRow() ) ) )
      event.consume();
  }

  /**************************************** isResourceCell ***************************************/
  private boolean isResourceCell( int column, int row )
  {
    // check for a body cell mapped to the Resource column
    return column >= 0 && column < m_table.getColumnsAxis().getCount()
        && m_table.getColumnsAxis().getDataIndex( column ) == 0 && row >= 0 && row < m_table.getRowsAxis().getCount();
  }

  /**************************************** activateDetail ***************************************/
  private boolean activateDetail( int column, int dataRow )
  {
    // keep one summary expanded and advance its working-period cursor in batches
    var row = m_data.row( dataRow );
    if ( row == null || row.shift() != null )
      return false;

    Slot slot = row.slot();
    if ( slot != null )
    {
      if ( !slot.hasGaps() )
        return false;

      boolean opening = slot != m_expanded;
      clearDetail();
      if ( opening )
      {
        m_expanded = slot;
        m_shiftCursor = m_results.shifts( slot );
      }
    }

    if ( m_shiftCursor != null )
    {
      for ( int i = 0; i < SHIFT_BATCH && m_shiftCursor.hasNext(); i++ )
        m_shifts.add( m_shiftCursor.next() );
      if ( !m_shiftCursor.hasNext() )
        m_shiftCursor = null;
    }

    // keep focus on the toggled summary or the first newly revealed period
    updateRows();
    int focusRow = m_table.getRowsAxis().getViewIndex( slot == null ? dataRow : m_data.summaryRow( slot ) );
    m_table.getFocusCell().setPosition( column, focusRow );
    m_table.getSelectCell().setPosition( column, focusRow );
    m_table.getSelection().clear();
    m_table.getSelection().select( column, focusRow, column, focusRow );
    m_table.scrollTo( m_table.getFocusCell() );
    return true;
  }

  /****************************************** clearDetail ****************************************/
  private void clearDetail()
  {
    // discard the previously expanded summary and its working periods
    m_expanded = null;
    m_shiftCursor = null;
    m_shifts.clear();
  }

  /****************************************** updateRows *****************************************/
  private void updateRows()
  {
    // project the current page with any working periods revealed beneath their summary
    m_data.showPage( m_pages.isEmpty() ? List.of() : m_pages.get( m_page ), m_expanded, m_shifts,
        m_shiftCursor != null );
  }

  /**************************************** refreshDisplay ***************************************/
  public void refreshDisplay()
  {
    // update resource labels and date formats while preserving the current page and shifts
    refreshResourceChoices();
    m_table.redraw();
  }

  /******************************************** refresh ******************************************/
  public void refresh()
  {
    // refresh the named resources and restart the report with the same filters
    refreshResourceChoices();
    m_filters = null;
    search();
  }

  /************************************* refreshResourceChoices **********************************/
  private void refreshResourceChoices()
  {
    // keep the selected resource by identity when its display label changes
    var selected = m_resource.getValue();
    var all = new ResourceChoice( null, "All named resources" );
    var choices = new ArrayList<ResourceChoice>();
    choices.add( all );
    var next = all;
    for ( int row = 1; row < m_plan.getResources().size(); row++ )
    {
      var resource = m_plan.getResource( row );
      if ( resource.isBlank() )
        continue;

      var choice = new ResourceChoice( resource, AllocationReportData.resourceLabel( m_plan, resource ) );
      choices.add( choice );
      if ( selected != null && selected.resource() == resource )
        next = choice;
    }

    if ( !m_resource.getItems().equals( choices ) )
    {
      m_refreshingResources = true;
      try
      {
        m_resource.getItems().setAll( choices );
        m_resource.setValue( next );
      }
      finally
      {
        m_refreshingResources = false;
      }
    }
  }

  /******************************************** search *******************************************/
  private void search()
  {
    // replace earlier pages when the schedule or any filter changes
    m_filterDelay.stop();

    Filters filters = null;
    ResourceAvailability results = null;
    Slot pending = null;
    String status = scheduleStatus();
    if ( status == null )
      try
      {
        Date from = m_from.getText().isBlank() ? null : Date.parse( m_from.getText().strip() );
        Date through = m_through.getText().isBlank() ? null : Date.parse( m_through.getText().strip() );
        BigDecimal spare = minimumSpare().stripTrailingZeros();
        if ( !m_workingTime.isValueValid() )
          throw new IllegalArgumentException( "Enter a valid minimum working time" );

        var selected = m_resource.getValue();
        var workingTime = m_workingTime.getTimeSpan();
        var entered = new Filters( selected, from, through, spare, workingTime );
        // focus loss may reformat a filter just as a row is expanded
        if ( entered.equals( m_filters ) )
          return;

        var resources = selected == null || selected.resource() == null
            ? m_resource.getItems().stream().skip( 1 ).map( ResourceChoice::resource ).toList()
            : List.of( selected.resource() );
        var calculation = new ResourceAvailability( m_plan, resources, from, through, spare, workingTime );
        pending = calculation.next();
        results = calculation;
        filters = entered;
        status = pending == null ? "No availability matches the filters" : "Schedule complete";
      }
      catch ( DateTimeException | ArithmeticException invalidDate )
      {
        status = "Enter valid From and Through dates";
      }
      catch ( IllegalArgumentException invalidFilter )
      {
        status = invalidFilter.getMessage();
      }

    m_filters = filters;
    m_pages.clear();
    m_results = results;
    m_pending = pending;
    m_status.setText( status );
    showPage( 0 );
  }

  /***************************************** scheduleStatus **************************************/
  private String scheduleStatus()
  {
    // base spare capacity on a complete, current schedule with trustworthy allocation information
    if ( m_plan.getScheduleOutcome() == ScheduleOutcome.NONE )
      return "Run Schedule (F9) to calculate availability";
    if ( m_plan.isScheduleOutOfDate() )
      return "Schedule out of date. Run Schedule (F9) to refresh availability.";
    if ( m_plan.getScheduleOutcome() != ScheduleOutcome.COMPLETE )
      return "Schedule partial. A complete schedule is needed to calculate availability.";
    if ( !m_plan.hasAllocationResults() && m_plan.getTasks().stream().anyMatch(
        task -> !task.isBlank() && task.getValue( Task.FIELD.Resources.ordinal() ) instanceof TaskResources ) )
      return "Run Schedule (F9) to calculate allocations for this saved plan.";
    return null;
  }

  /***************************************** minimumSpare ****************************************/
  private BigDecimal minimumSpare()
  {
    // a blank minimum accepts all positive spare quantities
    String text = m_spare.getText().strip();
    if ( text.isEmpty() )
      return BigDecimal.ZERO;
    if ( !text.matches( "(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)" ) )
      throw new IllegalArgumentException( "Enter a non-negative minimum spare quantity" );
    return new BigDecimal( text );
  }

  /******************************************* showPage ******************************************/
  private void showPage( int page )
  {
    // request one page at a time from the calculation, leaving later rows unmaterialised
    if ( page == m_pages.size() && m_pending != null )
    {
      var rows = new ArrayList<Slot>( PAGE_SIZE );
      do
      {
        rows.add( m_pending );
        m_pending = m_results.next();
      }
      while ( rows.size() < PAGE_SIZE && m_pending != null );
      m_pages.add( rows );
    }

    m_page = page;
    m_table.getSelection().clear();
    m_table.getFocusCell().setPosition( TableAxis.INVALID, TableAxis.INVALID );
    m_table.getSelectCell().setPosition( TableAxis.INVALID, TableAxis.INVALID );
    clearDetail();
    updateRows();
    m_table.getVerticalScrollBar().setValue( 0 );
    // show paging controls only when there is a preceding or following page
    boolean hasPrevious = page > 0;
    boolean hasNext = page + 1 < m_pages.size() || m_pending != null;
    m_paging.setVisible( hasPrevious || hasNext );
    m_pageLabel.setText( "Page " + ( page + 1 ) );
    m_previous.setDisable( !hasPrevious );
    m_next.setDisable( !hasNext );
  }
}
