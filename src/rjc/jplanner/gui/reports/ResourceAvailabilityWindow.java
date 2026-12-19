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
import java.util.List;

import javafx.animation.PauseTransition;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Group;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.stage.WindowEvent;
import javafx.util.Duration;
import rjc.jplanner.Main;
import rjc.jplanner.gui.TimeSpanField;
import rjc.jplanner.gui.reports.ReportResourcePicker.ResourceChoice;
import rjc.jplanner.plan.Plan;
import rjc.jplanner.plan.Plan.ScheduleOutcome;
import rjc.jplanner.plan.TimeSpan;
import rjc.jplanner.plan.resources.Resource;
import rjc.jplanner.plan.schedule.ResourceAvailability;
import rjc.jplanner.plan.schedule.ResourceAvailability.Slot;
import rjc.table.control.DateField;
import rjc.table.data.types.Date;
import rjc.table.data.types.DateTime;
import rjc.table.view.TableView;
import rjc.table.view.cell.CellDrawer;

/*************************************************************************************************/
/***************** Window for finding spare capacity in the retained schedule ********************/
/*************************************************************************************************/

public final class ResourceAvailabilityWindow extends Stage
{
  private static final int PAGE_SIZE = 2500; // summary rows on one page

  // validated filter values for the current results
  private record Filters( Resource resource, Date from, Date through, BigDecimal spare, TimeSpan workingTime )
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
  private final ReportResourcePicker     m_resource    = new ReportResourcePicker( false );              // selected resource or all named resources
  private final TextField                m_spare       = new TextField( "0.00" );                        // minimum spare capacity per row
  private final TimeSpanField            m_workingTime = new TimeSpanField();                            // minimum working time per finite row
  private final Label                    m_status      = new Label();                                    // schedule or validation status
  private final Label                    m_pageLabel   = new Label();                                    // current page number
  private final Button                   m_previous    = new Button( "Previous" );                       // display the preceding page
  private final Button                   m_next        = new Button( "Next" );                           // display the following page
  private final HBox                     m_paging      = new HBox( 8, m_previous, m_pageLabel, m_next ); // controls for multi-page results
  private final PauseTransition          m_filterDelay = new PauseTransition( Duration.millis( 180 ) );  // wait for typing
  private final List<List<Slot>>         m_pages       = new ArrayList<>();                              // pages already visited under these filters

  private ResourceAvailability           m_results;                                                      // calculation positioned at the next unread row
  private Filters                        m_filters;                                                      // filters used to calculate the current results
  private Slot                           m_pending;                                                      // first unread row, or null when the result is exhausted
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
      if ( !m_resource.isRefreshing() )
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
    // show working-time summaries in the existing report table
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

    // preserve summary order and keep the working-time heading visible
    ReportTable.configure( table );
    int[] widths = { 180, 215, 215, 145, 102, 102, 102 };
    for ( int column = 0; column < widths.length; column++ )
      table.getColumnsAxis().setNominalSize( column, widths[column] );

    return table;
  }

  /**************************************** refreshDisplay ***************************************/
  public void refreshDisplay()
  {
    // update resource labels and date formats while preserving the current page
    m_resource.refresh( m_plan );
    m_table.redraw();
  }

  /******************************************** refresh ******************************************/
  public void refresh()
  {
    // refresh the named resources and restart the report with the same filters
    m_resource.refresh( m_plan );
    m_filters = null;
    search();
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
        Date from = readFilterDate( m_from, "From" );
        Date through = readFilterDate( m_through, "Through" );
        BigDecimal spare = minimumSpare().stripTrailingZeros();
        if ( !m_workingTime.isValueValid() )
          throw new IllegalArgumentException( "Enter minimum working time in seconds, minutes, or hours." );

        Resource selected = m_resource.selectedResource();
        var workingTime = m_workingTime.getTimeSpan();
        var entered = new Filters( selected, from, through, spare, workingTime );
        // keep the page when only the displayed filter text or resource label changes
        if ( entered.equals( m_filters ) )
          return;

        var resources = selected == null
            ? m_resource.getItems().stream().skip( 1 ).map( ResourceChoice::resource ).toList()
            : List.of( selected );
        var calculation = new ResourceAvailability( m_plan, resources, from, through, spare, workingTime );
        pending = calculation.next();
        results = calculation;
        filters = entered;
        status = pending == null ? "No availability matches the filters" : "Schedule complete";
      }
      catch ( DateTimeException | ArithmeticException invalidDate )
      {
        status = "Enter valid From and Through dates.";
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
      return "Run Schedule (F9) to see availability.";
    if ( m_plan.isScheduleOutOfDate() )
      return "Schedule out of date. Run Schedule (F9).";
    if ( m_plan.getScheduleOutcome() != ScheduleOutcome.COMPLETE )
      return "Schedule incomplete. See Schedule Exceptions.";
    if ( !ResourceAvailability.hasKnownNamedOccupancy( m_plan ) )
      return "Saved schedule has no resource results. Run Schedule (F9).";
    return null;
  }

  /**************************************** readFilterDate ***************************************/
  private static Date readFilterDate( OptionalDateField field, String label )
  {
    // keep blank dates unbounded and identify the field when parsing fails
    String text = field.getText().strip();
    if ( text.isEmpty() )
      return null;

    try
    {
      return Date.parse( text );
    }
    catch ( DateTimeException | ArithmeticException | IllegalArgumentException failure )
    {
      throw new IllegalArgumentException( "Enter a valid " + label + " date.", failure );
    }
  }

  /***************************************** minimumSpare ****************************************/
  private BigDecimal minimumSpare()
  {
    // a blank minimum accepts all positive spare quantities
    String text = m_spare.getText().strip();
    if ( text.isEmpty() )
      return BigDecimal.ZERO;
    if ( !text.matches( "(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)" ) )
      throw new IllegalArgumentException( "Enter zero or a positive number for Minimum spare quantity." );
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
    ReportTable.clearSelection( m_table );
    m_data.showPage( m_pages.isEmpty() ? List.of() : m_pages.get( page ) );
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
